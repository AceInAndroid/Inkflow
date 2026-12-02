package com.aceinandroid.inkflow.ui.ai

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.NativeProgressIdentity
import com.aceinandroid.inkflow.R
import com.aceinandroid.inkflow.StoredBook
import com.aceinandroid.inkflow.ai.*
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import com.aceinandroid.inkflow.ui.theme.LocalEInkConfig
import com.aceinandroid.inkflow.ui.localization.localizedUndoResult
import com.aceinandroid.inkflow.ui.localization.taskStatusString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Local reads on open/search/filter. Only the generation confirmation starts the gateway. */
@Composable
fun BookHubContent(book: StoredBook, store: BookStore, snapshot: ReadingContextSnapshot,
                   onOpenSource: ((BookMaterialSource) -> Unit)? = null,
                   viewAuthorization: BookViewAuthorization? = null,
                   onViewAuthorizationChange: (BookViewAuthorization?) -> Unit = {},
                   taskScope: kotlinx.coroutines.CoroutineScope? = null,
                   taskJobState: MutableState<Job?>? = null,
                   closurePolicyId: String? = null,
                   onClosurePolicyChange: (String) -> Unit = {},
                   outlineModeState: MutableState<Boolean>? = null,
                   contentListState: LazyListState? = null,
                   contentQueryState: MutableState<String>? = null) {
    key(store, book.id) {
        BookHubBody(book, store, snapshot, onOpenSource, viewAuthorization, onViewAuthorizationChange,
            taskScope, taskJobState, closurePolicyId, onClosurePolicyChange, outlineModeState, contentListState, contentQueryState)
    }
}

/** Live UI projection only. A historical completion plan is never an executable target. */
private data class LiveReadingOutcomes(val snapshot: ReadingContextSnapshot,
    val boundary: Double, val outcomes: List<ReadingOutcome>)

private fun liveReadingOutcomes(store: BookStore, bookId: Long, snapshot: ReadingContextSnapshot): LiveReadingOutcomes {
    val fresh = requireNotNull(store.all().firstOrNull { it.id == bookId })
    require(fresh.title == snapshot.bookTitle)
    val boundary = minOf(fresh.progress, snapshot.readingProgress).coerceIn(0.0, 1.0)
    return LiveReadingOutcomes(snapshot, boundary, NativeReadingOutcomeRepository(store).load(bookId, snapshot))
}

@Composable
private fun BookHubBody(book: StoredBook, store: BookStore, snapshot: ReadingContextSnapshot,
    onOpenSource: ((BookMaterialSource) -> Unit)?, viewAuthorization: BookViewAuthorization?,
    onViewAuthorizationChange: (BookViewAuthorization?) -> Unit,
    taskScope: kotlinx.coroutines.CoroutineScope?, taskJobState: MutableState<Job?>?,
    closurePolicyId: String?, onClosurePolicyChange: (String) -> Unit,
    outlineModeState: MutableState<Boolean>?, contentListState: LazyListState?,
    contentQueryState: MutableState<String>?) {
    val context = LocalContext.current
    val outlineTouchHeight = if (LocalEInkConfig.current.enabled) 56.dp else 48.dp
    val scope = rememberCoroutineScope()
    val listState = contentListState ?: rememberLazyListState()
    val localOutlineModeState = rememberSaveable(book.id) { mutableStateOf(false) }
    var showOutline by (outlineModeState ?: localOutlineModeState)
    val repository = remember(store) { BookWikiRepository(store) }
    val tasks = remember(store) { ReadingTaskRepository(store) }
    val actions = remember(store) { NativeReadingActions(store) }
    val service = remember(store, context) { NativeBookGenerationService(context, store) }
    val noteRepository = remember(store) { NativeNoteOrganizationRepository(store) }
    val noteService = remember(store, context) { NativeNoteOrganizationService(context, store) }
    val completionRepository = remember(store) { NativeBookCompletionRepository(store) }
    var completionArchive by remember(store, book.id, snapshot) { mutableStateOf<BookCompletionArchive?>(null) }
    var completionLoading by remember(store, book.id, snapshot) { mutableStateOf(true) }
    var completionLoadFailed by remember(store, book.id, snapshot) { mutableStateOf(false) }
    var completionLoadVersion by remember(store, book.id) { mutableIntStateOf(0) }
    var completionBusy by remember(store, book.id, snapshot) { mutableStateOf(false) }
    var completionMutationFailed by remember(store, book.id, snapshot) { mutableStateOf(false) }
    var practiceOpen by rememberSaveable(book.id) { mutableStateOf(false) }
    var localClosureId by rememberSaveable(book.id) { mutableStateOf("fiction.immersion") }
    val closureId = closurePolicyId ?: localClosureId
    fun selectClosure(id: String) {
        if (closurePolicyId == null) localClosureId = id
        onClosurePolicyChange(id)
    }
    var live by remember { mutableStateOf<LiveReadingOutcomes?>(null) }
    var liveLoading by remember { mutableStateOf(true) }
    var liveVersion by remember { mutableIntStateOf(0) }
    var liveRefresh by remember { mutableIntStateOf(0) }
    var execution by remember { mutableStateOf<Job?>(null) }
    var executing by remember { mutableStateOf(false) }
    var executionVersion by remember { mutableIntStateOf(0) }
    var practiceTarget by remember { mutableStateOf<ReadingOutcome?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val latestSnapshot by rememberUpdatedState(snapshot)
    val latestClosure by rememberUpdatedState(closureId)
    val currentLive = live?.takeIf { it.snapshot == snapshot }
    val outcomes = currentLive?.outcomes.orEmpty()
    var timelineView by remember(book.id) { mutableStateOf(StoryTimelineView.STORY) }
    var timelineDensity by remember(book.id) { mutableStateOf(StoryTimelineDensity.STANDARD) }
    var timelineParticipant by remember(book.id) { mutableStateOf("") }
    var collapsedChapters by remember(book.id) { mutableStateOf(emptySet<String>()) }
    var notes by remember(book.id) { mutableStateOf(emptyList<OrganizationNote>()) }
    var reviews by remember(book.id) { mutableStateOf(emptyList<NoteOrganizationReview>()) }
    var selectedNotes by remember(book.id) { mutableStateOf(emptySet<String>()) }
    var organizationSelection by remember(book.id) { mutableStateOf<List<String>?>(null) }
    var taskRows by remember(book.id) { mutableStateOf(emptyList<StoredReadingTask>()) }
    var history by remember(book.id) { mutableStateOf(emptyList<ReadingActionRecord>()) }
    var category by remember(book.id) { mutableStateOf(BookHubCategory.CHAPTERS) }
    val localQueryState = rememberSaveable(book.id) { mutableStateOf("") }
    var query by (contentQueryState ?: localQueryState)
    var generationScope by remember(book.id) { mutableStateOf(GenerationScope.READ_BOUNDARY) }
    var selectionDialog by remember(book.id) { mutableStateOf<NativeBookGenerationKind?>(null) }
    var selectedHrefs by remember(book.id) { mutableStateOf(emptySet<String>()) }
    var selectableChapters by remember(book.id) { mutableStateOf(emptyList<Pair<String, String>>()) }
    var allViewConfirm by remember(book.id) { mutableStateOf(false) }
    val fullView = viewAuthorization?.let { it.bookId == book.id && it.userConfirmed } == true
    val viewSnapshot = if (fullView) snapshot.copy(progressPercent = 100, readingProgress = 1.0, chapterIndex = -1, readOffset = -1) else snapshot
    var plan by remember(book.id) { mutableStateOf<NativeBookGenerationPlan?>(null) }
    // New scope => an empty projection in this composition, before any load can suspend.
    // A→B→A also creates a fresh holder, so an old A load cannot revive its dialog.
    val materialProjection = remember(book.id, snapshot, viewAuthorization) { BookHubProjectionState() }
    val latestMaterialProjection by rememberUpdatedState(materialProjection)
    val materials = materialProjection.data?.materials.orEmpty()
    val boundary = materialProjection.data?.boundary ?: 0.0
    var sourceMaterialId by remember(materialProjection) { mutableStateOf<String?>(null) }
    var correction by remember(materialProjection) { mutableStateOf<BookMaterial?>(null) }
    var mysteryConfirmation by remember(materialProjection) { mutableStateOf<Pair<BookMaterial, MysteryResolution>?>(null) }
    var mysteryBusy by remember(materialProjection) { mutableStateOf(false) }
    var correctionText by remember(materialProjection) { mutableStateOf("") }
    var message by remember(book.id) { mutableStateOf<String?>(null) }
    var activeJob by (taskJobState ?: remember(book.id) { mutableStateOf<Job?>(null) })
    val errorMessage = stringResource(R.string.p1_error)
    val emptyMessage = stringResource(R.string.p1_generate_empty)

    suspend fun refreshLive() {
        val version = ++liveVersion
        val requestedSnapshot = snapshot
        liveLoading = true
        try {
            val loaded = withContext(Dispatchers.IO) { liveReadingOutcomes(store, book.id, requestedSnapshot) }
            if (version == liveVersion && latestSnapshot == requestedSnapshot) {
                live = loaded
                now = System.currentTimeMillis()
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) {
            if (version == liveVersion && latestSnapshot == requestedSnapshot) {
                live = null
                message = errorMessage
            }
        } finally {
            if (version == liveVersion && latestSnapshot == requestedSnapshot) liveLoading = false
        }
    }
    fun invalidateLive() {
        executionVersion++
        execution?.cancel()
        executing = false
        liveVersion++
        live = null
        liveLoading = true
        liveRefresh++
    }
    suspend fun refresh() {
        if (materialProjection !== latestMaterialProjection) return
        val materialRequest = materialProjection.beginRefresh()
        val loadVersion = ++completionLoadVersion
        completionLoading = true
        refreshLive()
        if (materialProjection !== latestMaterialProjection || !materialProjection.accepts(materialRequest)) return
        // Completion always uses the actual read snapshot, never the whole-book display grant.
        val loadedCompletion = withContext(Dispatchers.IO) {
            runCatching { completionRepository.load(book.id, snapshot) }
        }
        if (loadVersion == completionLoadVersion && materialProjection === latestMaterialProjection &&
            materialProjection.accepts(materialRequest)) {
            completionArchive = loadedCompletion.getOrNull()
            completionLoadFailed = loadedCompletion.isFailure
            completionLoading = false
        }
        val data = withContext(Dispatchers.IO) {
            val fresh = store.all().firstOrNull { it.id == book.id }
            val safe = minOf(fresh?.progress ?: 0.0, snapshot.readingProgress).coerceIn(0.0, 1.0)
            Triple(if (fullView) 1.0 else safe, repository.materials(book.id, safe, snapshot, viewAuthorization), tasks.list(book.id)) to actions.history(book.id)
        }
        val noteData = withContext(Dispatchers.IO) { noteRepository.notes(book.id) to noteRepository.reviews(book.id) }
        if (materialProjection !== latestMaterialProjection ||
            !materialProjection.publish(materialRequest, BookHubProjectionState.Data(data.first.first, data.first.second))) return
        if (materialProjection.material(sourceMaterialId) == null) sourceMaterialId = null
        if (correction?.let { materialProjection.material(it.id)?.version != it.version } == true) {
            correction = null
            correctionText = ""
        }
        notes = noteData.first; reviews = noteData.second
        selectedNotes = selectedNotes.intersect(notes.map { it.id }.toSet())
        taskRows = data.first.third; history = data.second
    }
    // Polling and in-flight action completions must call the latest composition's loader.
    val refreshCurrent by rememberUpdatedState<suspend () -> Unit>({ refresh() })
    fun localAction(onFinished: (Boolean) -> Unit = {}, block: suspend () -> Unit) {
        scope.launch {
            var succeeded = false
            try { withContext(Dispatchers.IO) { block() }; refreshCurrent(); succeeded = true }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { message = errorMessage }
            finally { onFinished(succeeded) }
        }
    }
    fun runTask(task: StoredReadingTask) {
        if (activeJob?.isActive == true) return
        activeJob = (taskScope ?: scope).launch {
            try { service.run(book.id, task.id, true) { updated ->
                taskRows = listOf(updated) + taskRows.filterNot { it.id == updated.id }
            } }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: GenerationReconfirmationRequiredException) {
                message = context.getString(R.string.inkflow_generation_reconfirm_legacy)
            }
            catch (_: Exception) { message = errorMessage }
            finally { if (kotlinx.coroutines.currentCoroutineContext().isActive) refreshCurrent() }
        }
    }
    suspend fun refreshFromEffect() {
        try { refreshCurrent() }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { if (materialProjection === latestMaterialProjection) message = errorMessage }
    }
    LaunchedEffect(book.id) {
        try {
            if (activeJob?.isActive != true) withContext(Dispatchers.IO) { tasks.restorePaused(book.id) }
            refreshFromEffect()
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { message = errorMessage }
    }
    LaunchedEffect(activeJob) {
        while (activeJob?.isActive == true) {
            refreshCurrent()
            kotlinx.coroutines.delay(500)
        }
        refreshCurrent()
    }
    LaunchedEffect(materialProjection) { refreshFromEffect() }

    val outline = ReadingOutlineProjector().project(book.id, boundary, materials,
        viewSnapshot.chapterIndex, viewSnapshot.readOffset)
    val grouped = materials.groupBy { BookWikiProjector.categories.getValue(it.kind) }
    val matching = materials.filter { query.isBlank() || "${it.title}\n${it.summary}\n${it.body}".contains(query, ignoreCase = true) }
    val timeline = StoryAtlasProjector().timeline(book.id, boundary, matching, timelineView, timelineDensity,
        timelineParticipant, collapsedChapters = collapsedChapters, chapterIndex = viewSnapshot.chapterIndex, readOffset = viewSnapshot.readOffset)
    val visible = if (category == BookHubCategory.TIMELINE) timeline.filterNot { it.collapsed }.flatMap { it.events }
        else grouped[category].orEmpty().filter { it in matching }
    val mysteryThreads = if (!showOutline && category == BookHubCategory.TIMELINE && timelineView == StoryTimelineView.MYSTERY) {
        remember(materials, boundary, viewSnapshot.chapterIndex, viewSnapshot.readOffset) {
            MysteryThreadProjector().project(book.id, boundary, materials, viewSnapshot.chapterIndex, viewSnapshot.readOffset)
        }
    } else emptyMap()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) invalidateLive()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(liveRefresh) { if (liveRefresh > 0) refreshCurrent() }
    DisposableEffect(snapshot, closureId) {
        onDispose { executionVersion++; execution?.cancel(); executing = false }
    }
    LaunchedEffect(snapshot, currentLive) {
        while (isActive) {
            val due = currentLive?.outcomes?.mapNotNull { it.dueAt }?.filter { it > now }?.minOrNull()
            delay(if (due == null) 60_000L else (due - now).coerceIn(1L, 60_000L))
            now = System.currentTimeMillis()
        }
    }
    val policy = ClosurePolicyRegistry().find(closureId)
    val nextAction = policy?.let {
        NextReadingActionResolver().resolve(book.id, it, outcomes, now, currentLive?.boundary ?: 0.0,
            snapshot.chapterIndex, snapshot.readOffset)
    }
    val nextReady = !liveLoading && !executing && currentLive != null && policy != null
    fun executeNext() {
        val expected = nextAction?.outcome ?: return
        if (!nextReady || expected.source != null && onOpenSource == null &&
            expected.kind in setOf(ReadingOutcomeKind.CHECKPOINT, ReadingOutcomeKind.DIFFICULTY)) return
        val capturedSnapshot = snapshot
        val capturedPolicy = policy ?: return
        executing = true
        val requestedVersion = ++executionVersion
        val requestedLiveVersion = liveVersion
        execution = scope.launch {
            try {
                val (fresh, verifiedSource) = withContext(Dispatchers.IO) {
                    val loaded = liveReadingOutcomes(store, book.id, capturedSnapshot)
                    val candidate = NextReadingActionResolver().resolve(book.id, capturedPolicy, loaded.outcomes,
                        System.currentTimeMillis(), loaded.boundary, capturedSnapshot.chapterIndex, capturedSnapshot.readOffset)
                    require(candidate.outcome == expected) { "Next action changed" }
                    val source = if (expected.kind in setOf(ReadingOutcomeKind.CHECKPOINT, ReadingOutcomeKind.DIFFICULTY)) {
                        // No view-all grant or frozen QueryBack navigation authorization is accepted here.
                        requireNotNull(NativeBookSourceResolver(store).resolve(book.id, requireNotNull(expected.source), capturedSnapshot))
                    } else null
                    loaded to source
                }
                currentCoroutineContext().ensureActive()
                if (requestedVersion != executionVersion || requestedLiveVersion != liveVersion ||
                    latestSnapshot != capturedSnapshot || latestClosure != capturedPolicy.id) return@launch
                live = fresh
                when (expected.kind) {
                    ReadingOutcomeKind.CARD, ReadingOutcomeKind.GOAL -> {
                        practiceTarget = expected
                        practiceOpen = true
                    }
                    ReadingOutcomeKind.CHECKPOINT, ReadingOutcomeKind.DIFFICULTY -> {
                        practiceOpen = false
                        practiceTarget = null
                        onOpenSource?.invoke(requireNotNull(verifiedSource))
                    }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                if (requestedVersion == executionVersion && requestedLiveVersion == liveVersion &&
                    latestSnapshot == capturedSnapshot && latestClosure == capturedPolicy.id) {
                    message = context.getString(R.string.inkflow_next_action_changed)
                    invalidateLive()
                }
            } finally { if (requestedVersion == executionVersion) executing = false }
        }
    }
    val nextControls: @Composable (Boolean) -> Unit = { childReady ->
        NextReadingActionContent(nextAction, nextReady && childReady &&
            (nextAction?.outcome?.kind !in setOf(ReadingOutcomeKind.CHECKPOINT, ReadingOutcomeKind.DIFFICULTY) || onOpenSource != null),
            loading = liveLoading || currentLive == null, onExecute = ::executeNext)
    }
    val eligibleNotes = notes.filter { it.source.length <= 32_000 }
    val busy = activeJob?.isActive == true
    // Do not measure a short placeholder list with the retained LazyListState. It would
    // clamp a source excursion's saved item/offset before the safe projection arrives.
    if (materialProjection.data == null) {
        Column(Modifier.fillMaxWidth().heightIn(min = 240.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(message ?: stringResource(R.string.inkflow_outline_loading))
            if (message != null) TextButton(onClick = { scope.launch { refreshFromEffect() } }) { Text(stringResource(R.string.p1_retry)) }
        }
    } else LazyColumn(Modifier.fillMaxWidth().heightIn(min = 240.dp), state = listState, contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(book.title, style = MaterialTheme.typography.titleLarge)
                Text(stringResource(if (fullView) R.string.inkflow_all_content_active else R.string.p1_hub_boundary), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { if (fullView) onViewAuthorizationChange(null) else allViewConfirm = true }) {
                    Text(stringResource(if (fullView) R.string.inkflow_return_safe_view else R.string.inkflow_view_all))
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GenerationScope.entries.forEach { scopeOption ->
                        FilterChip(generationScope == scopeOption, { generationScope = scopeOption }, label = {
                            Text(stringResource(when (scopeOption) {
                                GenerationScope.READ_BOUNDARY -> R.string.inkflow_scope_read
                                GenerationScope.SELECTED_CHAPTERS -> R.string.inkflow_scope_selected
                                GenerationScope.WHOLE_BOOK -> R.string.inkflow_scope_whole
                            }))
                        })
                    }
                }
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.p1_hub_search)) }, singleLine = true)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(showOutline, { showOutline = true }, modifier = Modifier.heightIn(min = outlineTouchHeight).testTag("book_outline_mode"),
                        label = { Text(stringResource(R.string.inkflow_ai_outline)) })
                    FilterChip(!showOutline, { showOutline = false }, modifier = Modifier.heightIn(min = outlineTouchHeight).testTag("book_materials_mode"),
                        label = { Text(stringResource(R.string.ai_book_hub)) })
                }
                if (showOutline) Text(stringResource(R.string.inkflow_outline_description), style = MaterialTheme.typography.bodySmall)
                if (!showOutline) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BookHubCategory.entries.forEach { item ->
                        FilterChip(category == item, { category = item }, label = {
                            Text("${categoryLabel(item)} (${grouped[item].orEmpty().size})")
                        })
                    }
                }
                Text(stringResource(R.string.p1_context_pack,
                    ReadingContextPackBuilder().build(book.id, boundary, materials).size), style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (if (showOutline) listOf(NativeBookGenerationKind.WIKI) else NativeBookGenerationKind.entries).forEach { kind ->
                        OutlinedButton(enabled = !busy, onClick = {
                            scope.launch {
                                try {
                                    if (generationScope == GenerationScope.SELECTED_CHAPTERS) {
                                        selectableChapters = withContext(Dispatchers.IO) { service.selectableChapters(book) }
                                        selectedHrefs = emptySet()
                                        selectionDialog = kind
                                    } else {
                                        val next = withContext(Dispatchers.IO) { service.plan(book, snapshot, kind, generationScope) }
                                        if (next.chapterHrefs.isEmpty()) message = emptyMessage else plan = next
                                    }
                                } catch (_: Exception) { message = errorMessage }
                            }
                        }) { Text(stringResource(if (showOutline) R.string.inkflow_outline_generate else when (kind) {
                            NativeBookGenerationKind.WIKI -> R.string.p1_generate_wiki
                            NativeBookGenerationKind.ATLAS -> R.string.p1_generate_atlas
                            NativeBookGenerationKind.NOTES -> R.string.p1_generate_notes
                        })) }
                    }
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
        items(taskRows, key = { "task:${it.id}" }) { task ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.p1_task_status, stringResource(taskStatusString(task.state.status)), (task.state.progress * 100).toInt()))
                    if (task.state.type in ReadingTaskStateMachine.supportedTypes) Text(stringResource(when (task.state.type) {
                        "native.book.atlas.v1" -> R.string.p1_generate_atlas
                        "native.book.notes.v1" -> R.string.p1_generate_notes
                        NativeNoteOrganizationRepository.TASK_TYPE -> R.string.p1_organize_notes
                        else -> R.string.p1_generate_wiki
                    }), style = MaterialTheme.typography.bodySmall)
                    if (task.state.type !in ReadingTaskStateMachine.supportedTypes) Text(stringResource(R.string.p1_task_unknown))
                    else {
                        if (task.state.status == "paused") Text(stringResource(R.string.p1_task_paused), style = MaterialTheme.typography.bodySmall)
                        if (!task.error.isNullOrBlank()) Text(stringResource(when (task.error) {
                            "schema_invalid" -> R.string.inkflow_generation_schema_error
                            "evidence_invalid" -> R.string.inkflow_generation_evidence_error
                            "provider_auth" -> R.string.inkflow_generation_auth_error
                            "provider_transport" -> R.string.inkflow_generation_transport_error
                            "source_changed" -> R.string.inkflow_generation_source_error
                            "boundary_changed" -> R.string.inkflow_generation_boundary_error
                            "output_limit" -> R.string.inkflow_generation_limit_error
                            else -> R.string.p1_error
                        }), style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (task.state.status in setOf("paused", "failed", "queued")) TextButton(enabled = !busy, onClick = { runTask(task) }) {
                                Text(stringResource(if (task.state.status == "failed") R.string.p1_retry else R.string.p1_resume))
                            }
                            if (task.state.status == "running") TextButton(onClick = {
                                localAction { tasks.get(book.id, task.id)?.let { if (it.state.status in setOf("running", "queued")) tasks.transition(it, ReadingTaskEvent.PAUSE) } }
                                activeJob?.cancel()
                            }) { Text(stringResource(R.string.p1_pause)) }
                            if (task.state.status in setOf("queued", "paused", "running", "failed")) TextButton(onClick = {
                                localAction { tasks.get(book.id, task.id)?.let { if (it.state.status in setOf("queued", "running", "paused", "failed")) tasks.transition(it, ReadingTaskEvent.CANCEL) } }
                                activeJob?.cancel()
                            }) { Text(stringResource(R.string.p1_cancel)) }
                        }
                    }
                }
            }
        }
        if (!showOutline && category == BookHubCategory.RECORDS) {
            item(key = "book-completion") {
                BookCompletionSection(book.id, snapshot, closureId, completionArchive,
                    completionLoading, completionLoadFailed, completionBusy,
                    onPrepare = { summary -> withContext(Dispatchers.IO) {
                        completionRepository.prepare(book.id, snapshot, closureId, summary)
                    } },
                    onComplete = { displayed ->
                        if (!completionBusy) {
                            completionBusy = true; completionMutationFailed = false
                            localAction(onFinished = { succeeded ->
                                completionBusy = false; completionMutationFailed = !succeeded
                            }) { actions.completeBook(displayed, userAuthorized = true,
                                deviceId = NativeProgressIdentity.getOrCreate(context)) }
                        }
                    },
                    onReopen = { displayed ->
                        if (!completionBusy) {
                            completionBusy = true; completionMutationFailed = false
                            localAction(onFinished = { succeeded ->
                                completionBusy = false; completionMutationFailed = !succeeded
                            }) { actions.reopenBook(book.id, displayed, snapshot, userAuthorized = true,
                                deviceId = NativeProgressIdentity.getOrCreate(context)) }
                        }
                    },
                    onProcessPending = {
                        val firstPending = outcomes.indexOfFirst { it.status in setOf("active", "pending", "unresolved") }.coerceAtLeast(0)
                        scope.launch { listState.animateScrollToItem(taskRows.size + 3 + firstPending) }
                    },
                    onRefresh = { localAction {} })
                if (completionMutationFailed) Text(stringResource(R.string.inkflow_book_completion_write_failed),
                    color = MaterialTheme.colorScheme.error)
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.p1_reading_outcomes), style = MaterialTheme.typography.titleMedium)
                    TextButton(enabled = nextReady, onClick = { practiceTarget = null; practiceOpen = true }) { Text(stringResource(R.string.inkflow_practice_title)) }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        ClosurePolicyRegistry().policies.forEach { choice ->
                            FilterChip(closureId == choice.id, onClick = { selectClosure(choice.id) },
                                modifier = Modifier.testTag("next_policy:${choice.id}"), label = {
                                Text(stringResource(when (choice.id) {
                                    "fiction.immersion" -> R.string.p1_closure_fiction
                                    "knowledge.argument" -> R.string.p1_closure_knowledge
                                    else -> R.string.p1_closure_reflection
                                }))
                            })
                        }
                    }
                    Text(stringResource(R.string.p1_outcomes_counts, outcomes.count { it.status in setOf("completed", "resolved") }, outcomes.size))
                    nextControls(true)
                    Text(stringResource(R.string.p1_outcomes_local), style = MaterialTheme.typography.bodySmall)
                }
            }
            items(outcomes, key = { "outcome:${it.kind}:${it.id}" }) { outcome ->
                Column {
                    Text(outcome.title)
                    Row {
                        if (outcome.source != null && onOpenSource != null) TextButton(enabled = nextReady, onClick = { outcome.source?.let(onOpenSource) }) {
                            Text(stringResource(R.string.p1_open_source))
                        }
                        if (outcome.kind != ReadingOutcomeKind.CARD && outcome.status in setOf("active", "pending", "unresolved"))
                            TextButton(enabled = nextReady, onClick = { invalidateLive(); localAction { actions.completeOutcome(book.id, outcome, snapshot, true) } }) {
                                Text(stringResource(R.string.p1_complete_outcome))
                            }
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.p1_existing_notes), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.p1_organize_description), style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton(enabled = eligibleNotes.isNotEmpty() && eligibleNotes.size <= 100, onClick = { selectedNotes = eligibleNotes.map { it.id }.toSet() }) {
                            Text(stringResource(R.string.p1_select_book_notes))
                        }
                        TextButton(enabled = selectedNotes.isNotEmpty(), onClick = { selectedNotes = emptySet() }) {
                            Text(stringResource(R.string.p1_clear_selection))
                        }
                    }
                    OutlinedButton(enabled = !busy && selectedNotes.isNotEmpty() && selectedNotes.size <= 100,
                        onClick = { organizationSelection = selectedNotes.toList() }) {
                        Text(stringResource(R.string.p1_organize_selected, selectedNotes.size))
                    }
                    if (notes.isEmpty()) Text(stringResource(R.string.p1_no_existing_notes))
                }
            }
            items(notes.filter { query.isBlank() || "${it.title}\n${it.body}".contains(query, true) }, key = { "existing:${it.id}" }) { note ->
                Row(Modifier.fillMaxWidth()) {
                    Checkbox(note.id in selectedNotes, enabled = note.source.length <= 32_000, onCheckedChange = { checked ->
                        selectedNotes = if (checked) selectedNotes + note.id else selectedNotes - note.id
                    })
                    Column(Modifier.weight(1f).padding(top = 8.dp)) {
                        Text(note.title.ifBlank { stringResource(R.string.p1_untitled_note) }, style = MaterialTheme.typography.titleSmall)
                        if (note.body.isNotBlank()) Text(note.body.take(300), style = MaterialTheme.typography.bodySmall)
                        if (note.source.length > 32_000) Text(stringResource(R.string.p1_note_too_large), style = MaterialTheme.typography.bodySmall)
                        if (note.tags.isNotEmpty()) Text(note.tags.joinToString(" · "), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            if (reviews.isNotEmpty()) item { Text(stringResource(R.string.p1_review_organization), style = MaterialTheme.typography.titleMedium) }
            items(reviews, key = { "review:${it.id}" }) { review ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.p1_before), style = MaterialTheme.typography.labelMedium)
                        Text(review.original.title); Text(review.original.body)
                        Text(review.original.tags.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        HorizontalDivider()
                        Text(stringResource(R.string.p1_proposed), style = MaterialTheme.typography.labelMedium)
                        Text(review.proposed.title); Text(review.proposed.body)
                        Text(review.proposed.tags.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        if (review.conflicted) Text(stringResource(R.string.p1_note_conflict), color = MaterialTheme.colorScheme.error)
                        Row {
                            TextButton(enabled = !review.conflicted && !busy, onClick = {
                                localAction { actions.reviewNoteOrganization(book.id, review.id, true, true) }
                            }) { Text(stringResource(R.string.p1_accept)) }
                            TextButton(enabled = !busy, onClick = {
                                localAction { actions.reviewNoteOrganization(book.id, review.id, false, true) }
                            }) { Text(stringResource(R.string.p1_reject)) }
                        }
                    }
                }
            }
        }
        if (!showOutline && category == BookHubCategory.CHARACTERS) {
            val graph = ReadingRelationshipGraph().project(book.id, boundary, visible, viewSnapshot.chapterIndex, viewSnapshot.readOffset)
            if (graph.edges.isNotEmpty()) item { SourcedCharacterGraph(graph) { sourceMaterialId = it.id } }
        }
        if (!showOutline && category == BookHubCategory.TIMELINE) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        StoryTimelineView.entries.forEach { choice ->
                            FilterChip(timelineView == choice, onClick = { timelineView = choice }, label = { Text(stringResource(when (choice) {
                                StoryTimelineView.STORY -> R.string.p1_view_story
                                StoryTimelineView.MYSTERY -> R.string.p1_view_mystery
                                StoryTimelineView.CHARACTER -> R.string.p1_view_character
                                StoryTimelineView.RELATIONSHIP -> R.string.p1_view_relationship
                            })) })
                        }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        StoryTimelineDensity.entries.forEach { choice ->
                            FilterChip(timelineDensity == choice, onClick = { timelineDensity = choice }, label = { Text(stringResource(when (choice) {
                                StoryTimelineDensity.COMPACT -> R.string.p1_density_compact
                                StoryTimelineDensity.STANDARD -> R.string.p1_density_standard
                                StoryTimelineDensity.COMPLETE -> R.string.p1_density_complete
                            })) })
                        }
                    }
                    if (timelineView == StoryTimelineView.CHARACTER) OutlinedTextField(timelineParticipant, { timelineParticipant = it },
                        label = { Text(stringResource(R.string.p1_participant_filter)) }, singleLine = true)
                    Text(stringResource(R.string.p1_timeline_order), style = MaterialTheme.typography.bodySmall)
                }
            }
            items(timeline, key = { "chapter-group:${it.id}" }) { chapter ->
                TextButton(onClick = {
                    collapsedChapters = if (chapter.collapsed) collapsedChapters - chapter.id else collapsedChapters + chapter.id
                }) { Text("${if (chapter.collapsed) "+" else "−"} ${chapter.title} (${chapter.events.size})") }
            }
        }
        if (showOutline) {
            val rows = outline.flatMap { entry ->
                val children = entry.children.filter { it in matching }
                if (entry.material in matching || children.isNotEmpty())
                    listOf(entry.material to false) + children.map { it to true }
                else emptyList()
            }
            if (rows.isEmpty()) item { Text(stringResource(R.string.inkflow_outline_empty), Modifier.testTag("book_outline_empty")) }
            items(rows, key = { "outline:${it.first.id}" }) { (material, child) ->
                ReadingOutlineCard(material, child, onSources = { sourceMaterialId = material.id })
            }
        }
        if (!showOutline && visible.isEmpty()) item { Text(stringResource(R.string.p1_hub_empty), style = MaterialTheme.typography.bodyMedium) }
        items(if (showOutline) emptyList() else visible, key = { "material:${it.id}" }) { material ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(material.title, style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(if (material.userCorrected) R.string.p1_corrected
                        else if (material.epistemicStatus == "agentInference") R.string.p1_inference else R.string.p1_fact),
                        style = MaterialTheme.typography.labelSmall)
                    if (material.summary.isNotBlank()) Text(material.summary)
                    if (material.body.isNotBlank() && material.body != material.summary) Text(material.body)
                    Text(material.sources.first().chapterTitle, style = MaterialTheme.typography.bodySmall)
                    mysteryThreads[material.id]?.links?.forEach { link ->
                        val label = when (link.kind) {
                            MysteryLinkKind.CLUE -> R.string.mystery_link_clue
                            MysteryLinkKind.EVENT -> R.string.mystery_link_event
                            MysteryLinkKind.REVELATION -> R.string.mystery_link_revelation
                        }
                        TextButton(onClick = { sourceMaterialId = link.material.id }) {
                            Column {
                                Text(stringResource(label, link.material.title))
                                if (link.material.epistemicStatus == "agentInference") Text(stringResource(R.string.p1_inference),
                                    style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    if (material.kind == "fiction.mystery") {
                        val resolution = MysteryDecisionPolicy.visible(material.story?.readerDecision, boundary,
                            viewSnapshot.chapterIndex, viewSnapshot.readOffset)?.resolution ?: MysteryResolution.OPEN
                        Text(stringResource(if (resolution == MysteryResolution.RESOLVED) R.string.mystery_reader_resolved
                            else R.string.mystery_reader_open), Modifier.testTag("mystery_state:${material.id}"),
                            style = MaterialTheme.typography.labelSmall)
                        val readable = BookWikiProjector().visible(book.id, snapshot.readingProgress, listOf(material),
                            snapshot.chapterIndex, snapshot.readOffset).isNotEmpty()
                        if (readable) TextButton(enabled = !mysteryBusy, onClick = {
                            mysteryConfirmation = material to if (resolution == MysteryResolution.RESOLVED)
                                MysteryResolution.OPEN else MysteryResolution.RESOLVED
                        }, modifier = Modifier.heightIn(min = outlineTouchHeight).testTag("mystery_change:${material.id}")) {
                            Text(stringResource(if (resolution == MysteryResolution.RESOLVED) R.string.mystery_reopen
                                else R.string.mystery_resolve))
                        }
                    } else material.story?.stage?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton(onClick = { sourceMaterialId = material.id }) { Text(stringResource(R.string.p1_sources)) }
                        if (material.kind.startsWith("wiki.")) {
                            TextButton(onClick = { correction = material; correctionText = material.body.ifBlank { material.summary } }) { Text(stringResource(R.string.p1_correct)) }
                            TextButton(onClick = { localAction { actions.hideWiki(book.id, material.id, material.version, true) } }) { Text(stringResource(R.string.p1_hide)) }
                        }
                        if (material.kind == "note.suggestion") {
                            TextButton(onClick = { localAction { actions.reviewSuggestion(book.id, material.id, true, true) } }) { Text(stringResource(R.string.p1_accept)) }
                            TextButton(onClick = { localAction { actions.reviewSuggestion(book.id, material.id, false, true) } }) { Text(stringResource(R.string.p1_reject)) }
                        }
                    }
                }
            }
        }
        if (history.isNotEmpty()) item { Text(stringResource(R.string.p1_history), style = MaterialTheme.typography.titleMedium) }
        items(history.take(20), key = { "action:${it.id}" }) { action ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val actionLabel = when (action.kind) {
                    "completion.complete" -> stringResource(R.string.inkflow_book_completion_completed)
                    "completion.reopen" -> stringResource(R.string.inkflow_book_completion_reopened)
                    "mystery.resolve" -> stringResource(R.string.mystery_reader_resolved)
                    "mystery.reopen" -> stringResource(R.string.mystery_reader_open)
                    else -> action.title.ifBlank { stringResource(R.string.p1_saved_material) }
                }
                Text(actionLabel, Modifier.weight(1f))
                TextButton(enabled = action.status == "applied", onClick = {
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) { actions.undo(action.id) }
                            message = context.getString(R.string.p1_undo_result, context.localizedUndoResult(result))
                            refreshCurrent()
                        } catch (_: Exception) { message = errorMessage }
                    }
                }) { Text(stringResource(R.string.p1_undo)) }
            }
        }
    }
    organizationSelection?.let { ids ->
        AlertDialog(onDismissRequest = { organizationSelection = null },
            title = { Text(stringResource(R.string.p1_organize_notes)) },
            text = { Text(stringResource(R.string.p1_organize_confirmation, ids.size)) },
            confirmButton = { TextButton(onClick = {
                organizationSelection = null
                scope.launch {
                    try {
                        val task = withContext(Dispatchers.IO) { noteService.create(book.id, ids, true) }
                        refreshCurrent(); runTask(task)
                    } catch (_: Exception) { message = errorMessage }
                }
            }) { Text(stringResource(R.string.p1_generate_start)) } },
            dismissButton = { TextButton(onClick = { organizationSelection = null }) { Text(stringResource(R.string.p1_cancel)) } })
    }
    fun closePractice() { practiceOpen = false; practiceTarget = null; invalidateLive() }
    if (practiceOpen) Dialog(onDismissRequest = ::closePractice,
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                TextButton(onClick = ::closePractice, modifier = Modifier.testTag("next_practice_close")) { Text(stringResource(R.string.close)) }
                Box(Modifier.weight(1f)) {
                    ReadingPracticeContent(book.id, store, snapshot, onOpenSource?.let { open ->
                        { source -> closePractice(); open(source) }
                    }, target = practiceTarget, onOutcomesChanged = ::invalidateLive,
                        nextActionContent = nextControls)
                }
            }
        }
    }
    if (allViewConfirm) AlertDialog(onDismissRequest = { allViewConfirm = false },
        title = { Text(stringResource(R.string.inkflow_view_all)) },
        text = { Text(stringResource(R.string.inkflow_view_all_warning)) },
        confirmButton = { TextButton(onClick = { allViewConfirm = false; onViewAuthorizationChange(BookViewAuthorization(book.id, true)) }) { Text(stringResource(R.string.inkflow_view_all)) } },
        dismissButton = { TextButton(onClick = { allViewConfirm = false }) { Text(stringResource(R.string.p1_cancel)) } })
    selectionDialog?.let { kind ->
        AlertDialog(onDismissRequest = { selectionDialog = null }, title = { Text(stringResource(R.string.inkflow_scope_selected)) },
            text = { LazyColumn { items(selectableChapters, key = { it.first }) { (href, title) ->
                Row(Modifier.fillMaxWidth().clickable { selectedHrefs = if (href in selectedHrefs) selectedHrefs - href else selectedHrefs + href }) {
                    Checkbox(href in selectedHrefs, null); Text(title, Modifier.padding(vertical = 12.dp))
                }
            } } }, confirmButton = { TextButton(enabled = selectedHrefs.isNotEmpty(), onClick = {
                selectionDialog = null
                scope.launch {
                    try { plan = withContext(Dispatchers.IO) { service.plan(book, snapshot, kind, GenerationScope.SELECTED_CHAPTERS, selectedHrefs.toList()) } }
                    catch (_: Exception) { message = errorMessage }
                }
            }) { Text(stringResource(R.string.p1_generate_confirm)) } },
            dismissButton = { TextButton(onClick = { selectionDialog = null }) { Text(stringResource(R.string.p1_cancel)) } })
    }
    plan?.let { prepared ->
        AlertDialog(onDismissRequest = { plan = null }, title = { Text(stringResource(R.string.p1_generate_confirm)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.p1_generate_scope, prepared.chapterHrefs.size, (prepared.boundary * 100).toInt()))
                Text(stringResource(R.string.inkflow_generation_size, prepared.estimatedCharacters))
                if (prepared.scope != GenerationScope.READ_BOUNDARY) Text(stringResource(R.string.inkflow_scope_warning))
            } },
            confirmButton = { TextButton(onClick = {
                plan = null
                scope.launch {
                    try {
                        val task = withContext(Dispatchers.IO) { service.create(prepared, true, scopeAuthorized = prepared.scope != GenerationScope.READ_BOUNDARY) }
                        refreshCurrent(); runTask(task)
                    } catch (_: Exception) { message = errorMessage }
                }
            }) { Text(stringResource(R.string.p1_generate_start)) } },
            dismissButton = { TextButton(onClick = { plan = null }) { Text(stringResource(R.string.p1_cancel)) } })
    }
    mysteryConfirmation?.takeIf { materialProjection.material(it.first.id) == it.first }?.let { (material, resolution) ->
        AlertDialog(onDismissRequest = { if (!mysteryBusy) mysteryConfirmation = null },
            modifier = Modifier.testTag("mystery_confirmation"),
            title = { Text(stringResource(if (resolution == MysteryResolution.RESOLVED) R.string.mystery_resolve else R.string.mystery_reopen)) },
            text = { Text(stringResource(R.string.mystery_decision_confirm, material.title)) },
            confirmButton = { TextButton(enabled = !mysteryBusy, onClick = {
                mysteryBusy = true
                localAction(onFinished = { succeeded -> mysteryBusy = false; if (succeeded) mysteryConfirmation = null }) {
                    actions.setMysteryResolution(book.id, material, snapshot, resolution, true)
                }
            }, modifier = Modifier.testTag("mystery_confirm")) { Text(stringResource(R.string.p1_save)) } },
            dismissButton = { TextButton(enabled = !mysteryBusy, onClick = { mysteryConfirmation = null },
                modifier = Modifier.testTag("mystery_cancel")) { Text(stringResource(R.string.p1_cancel)) } })
    }
    materialProjection.material(sourceMaterialId)?.let { material ->
        AlertDialog(onDismissRequest = { sourceMaterialId = null }, title = { Text(stringResource(R.string.p1_source_title)) },
            text = { LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) { items(material.sources) { source ->
                Column { Text(source.chapterTitle); Text(source.text)
                    if (onOpenSource != null) TextButton(onClick = { sourceMaterialId = null; onOpenSource(source) }) {
                        Text(stringResource(R.string.p1_open_source))
                    }
                }
            } } }, confirmButton = { TextButton(onClick = { sourceMaterialId = null }) { Text(stringResource(R.string.p1_close)) } })
    }
    correction?.takeIf { materialProjection.material(it.id)?.version == it.version }?.let { material ->
        AlertDialog(onDismissRequest = { correction = null }, title = { Text(stringResource(R.string.p1_correct)) },
            text = { OutlinedTextField(correctionText, { correctionText = it }, label = { Text(stringResource(R.string.p1_edit_label)) }) },
            confirmButton = { TextButton(enabled = correctionText.isNotBlank(), onClick = {
                val text = correctionText; correction = null
                localAction { actions.correctWiki(book.id, material.id, material.version, text, true) }
            }) { Text(stringResource(R.string.p1_save)) } },
            dismissButton = { TextButton(onClick = { correction = null }) { Text(stringResource(R.string.p1_cancel)) } })
    }
}

@Composable private fun categoryLabel(category: BookHubCategory): String = stringResource(when (category) {
    BookHubCategory.CHAPTERS -> R.string.p1_hub_chapters
    BookHubCategory.CHARACTERS -> R.string.p1_hub_characters
    BookHubCategory.TIMELINE -> R.string.p1_hub_timeline
    BookHubCategory.CONCEPTS -> R.string.p1_hub_concepts
    BookHubCategory.RECORDS -> R.string.p1_hub_records
})

@Composable private fun SourcedCharacterGraph(graph: SourcedRelationshipGraph, onSource: (BookMaterial) -> Unit) {
    var full by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val limit = if (full) 60 else 12
    val nodes = graph.nodes.take(limit)
    val edges = graph.edges.filter { it.relationship!!.from in nodes && it.relationship!!.to in nodes }
    val lineColor = MaterialTheme.colorScheme.outline
    val nodeColor = MaterialTheme.colorScheme.secondaryContainer
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.p1_relationship_graph), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.p1_graph_description), style = MaterialTheme.typography.bodySmall)
        Row {
            FilterChip(!full, onClick = { full = false; zoom = 1f; pan = androidx.compose.ui.geometry.Offset.Zero }, label = { Text(stringResource(R.string.p1_density_compact)) })
            FilterChip(full, onClick = { full = true; zoom = 1f; pan = androidx.compose.ui.geometry.Offset.Zero }, label = { Text(stringResource(R.string.p1_density_complete)) })
        }
        Box(Modifier.fillMaxWidth().height(320.dp).clipToBounds().pointerInput(graph.nodes) {
            detectTransformGestures { _, drag, scale, _ ->
                zoom = (zoom * scale).coerceIn(0.5f, 4f)
                pan += drag
            }
        }) {
        BoxWithConstraints(Modifier.fillMaxSize().graphicsLayer {
            scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y
        }) {
            val width = maxWidth
            fun point(index: Int): Pair<Float, Float> {
                val angle = -Math.PI / 2 + index * 2 * Math.PI / nodes.size.coerceAtLeast(1)
                return (.5f + .37f * kotlin.math.cos(angle).toFloat()) to (.5f + .37f * kotlin.math.sin(angle).toFloat())
            }
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                edges.forEach { material ->
                    val edge = material.relationship!!
                    val start = point(nodes.indexOf(edge.from)); val end = point(nodes.indexOf(edge.to))
                    drawLine(lineColor, androidx.compose.ui.geometry.Offset(start.first * size.width, start.second * size.height),
                        androidx.compose.ui.geometry.Offset(end.first * size.width, end.second * size.height), strokeWidth = 2.dp.toPx())
                }
                nodes.forEachIndexed { index, _ ->
                    val p = point(index)
                    drawCircle(nodeColor, 28.dp.toPx(), androidx.compose.ui.geometry.Offset(p.first * size.width, p.second * size.height))
                }
            }
            nodes.forEachIndexed { index, label ->
                val p = point(index)
                Box(Modifier.offset(x = width * p.first - 38.dp, y = 320.dp * p.second - 24.dp).width(76.dp).height(48.dp).clickable {
                    onSource(graph.characters.firstOrNull { it.title == label } ?: graph.edges.first {
                        it.relationship!!.from == label || it.relationship!!.to == label })
                },
                    contentAlignment = androidx.compose.ui.Alignment.Center) {
                    Text(label, maxLines = 2, style = MaterialTheme.typography.labelSmall,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
        }
        // Every edge retains its own evidence, including different relationship states at different points.
        edges.forEach { material ->
            val edge = material.relationship!!
            TextButton(onClick = { onSource(material) }) { Text("${edge.from} → ${edge.to}: ${edge.relation}") }
        }
        if (graph.nodes.size > nodes.size) Text(stringResource(R.string.p1_graph_limit, limit), style = MaterialTheme.typography.bodySmall)
    }
}

/** Shared by the hub and its existing practice flow; no second resolver or historical plan. */
@Composable
internal fun NextReadingActionContent(action: NextReadingAction?, enabled: Boolean, loading: Boolean,
    onExecute: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.p1_next_reading_action), style = MaterialTheme.typography.labelMedium)
        val outcome = action?.outcome
        if (loading) Text(stringResource(R.string.inkflow_next_action_loading))
        else if (outcome == null) Text(stringResource(R.string.p1_continue_reading), Modifier.testTag("next_action_passive"))
        else {
            Text(outcome.title, Modifier.testTag("next_action_title:${outcome.kind}:${outcome.id}"))
            TextButton(enabled = enabled, modifier = Modifier.testTag("next_action_execute"), onClick = onExecute) {
                Text(stringResource(R.string.inkflow_next_action_open))
            }
        }
    }
}
