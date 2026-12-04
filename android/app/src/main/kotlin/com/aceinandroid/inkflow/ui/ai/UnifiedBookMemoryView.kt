package com.aceinandroid.inkflow.ui.ai

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.R
import com.aceinandroid.inkflow.StoredBook
import com.aceinandroid.inkflow.ai.*
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import com.aceinandroid.inkflow.ui.localization.localizedUndoResult
import com.aceinandroid.inkflow.ui.localization.taskStatusString
import com.aceinandroid.inkflow.ui.theme.LocalEInkConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified local Book Memory view that consolidates Outline, Characters, Concepts, Questions,
 * Notes, and Global Reader Memory into one clean, editable Markdown workspace.
 * Strictly read-only on open/search/filter (zero model calls); all writes are transactional & undoable.
 */
@Composable
fun UnifiedBookMemoryView(
    book: StoredBook,
    store: BookStore,
    snapshot: ReadingContextSnapshot,
    viewAuthorization: BookViewAuthorization?,
    onViewAuthorizationChange: (BookViewAuthorization?) -> Unit,
    onOpenSource: ((BookMaterialSource) -> Unit)?,
    onAskAiWithPrompt: (String) -> Unit,
    initialSection: BookMemorySection = BookMemorySection.OVERVIEW,
    taskScope: kotlinx.coroutines.CoroutineScope? = null,
    taskJobState: MutableState<Job?>? = null,
    listState: LazyListState = rememberLazyListState(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isEInk = LocalEInkConfig.current.enabled
    val memoryStore = remember(context, store) { NativeLocalMemoryStore(context, store) }
    val actions = remember(store) { NativeReadingActions(store) }
    val tasks = remember(store) { ReadingTaskRepository(store) }
    val generationService = remember(context, store) { NativeBookGenerationService(context, store) }

    var selectedSection by rememberSaveable(book.id) { mutableStateOf(initialSection) }
    LaunchedEffect(initialSection) { selectedSection = initialSection }

    var query by rememberSaveable(book.id) { mutableStateOf("") }
    var docs by remember(book.id, snapshot, viewAuthorization) { mutableStateOf<List<BookMemoryDocument>>(emptyList()) }
    var loading by remember(book.id, snapshot, viewAuthorization) { mutableStateOf(true) }
    var taskRows by remember(book.id) { mutableStateOf<List<StoredReadingTask>>(emptyList()) }
    var history by remember(book.id) { mutableStateOf<List<ReadingActionRecord>>(emptyList()) }
    var statusMessage by remember(book.id) { mutableStateOf<String?>(null) }

    var editingSection by remember(book.id) { mutableStateOf<BookMemorySection?>(null) }
    var editorTitle by remember(book.id) { mutableStateOf("") }
    var editorBody by remember(book.id) { mutableStateOf("") }
    var globalMemoryOpen by remember { mutableStateOf(false) }
    var historyOpen by remember { mutableStateOf(false) }
    var fullViewConfirmOpen by remember { mutableStateOf(false) }
    var organizePlan by remember(book.id) { mutableStateOf<NativeBookGenerationPlan?>(null) }
    var activeJob by (taskJobState ?: remember(book.id) { mutableStateOf<Job?>(null) })

    val fullView = viewAuthorization?.let { it.bookId == book.id && it.userConfirmed } == true
    val busy = activeJob?.isActive == true

    suspend fun reload() {
        loading = true
        try {
            val loaded = withContext(Dispatchers.IO) {
                Triple(
                    memoryStore.loadBookMemory(book.id, snapshot, viewAuthorization, includeLegacyAndNotes = true),
                    tasks.list(book.id),
                    actions.history(book.id),
                )
            }
            docs = loaded.first
            taskRows = loaded.second
            history = loaded.third
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            statusMessage = context.getString(R.string.p1_error)
        } finally {
            loading = false
        }
    }

    LaunchedEffect(book.id, snapshot, viewAuthorization) {
        if (!busy) runCatching { withContext(Dispatchers.IO) { tasks.restorePaused(book.id) } }
        reload()
    }
    LaunchedEffect(activeJob) {
        while (activeJob?.isActive == true) {
            reload()
            delay(600)
        }
        reload()
    }

    fun runTask(task: StoredReadingTask) {
        if (activeJob?.isActive == true) return
        activeJob = (taskScope ?: scope).launch {
            try {
                generationService.run(book.id, task.id, true) { updated ->
                    taskRows = listOf(updated) + taskRows.filterNot { it.id == updated.id }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: GenerationReconfirmationRequiredException) {
                statusMessage = context.getString(R.string.inkflow_generation_reconfirm_legacy)
            } catch (_: Exception) {
                statusMessage = context.getString(R.string.p1_error)
            } finally {
                if (isActive) reload()
            }
        }
    }

    val grouped = remember(docs) { docs.groupBy { it.section } }
    val filtered = remember(docs, selectedSection, query) {
        grouped[selectedSection].orEmpty().filter {
            query.isBlank() || "${it.title}\n${it.markdown}".contains(query, ignoreCase = true)
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Compact header toolbar: Spoiler boundary toggle + Global Memory + Undo History
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AssistChip(
                onClick = {
                    if (fullView) onViewAuthorizationChange(null)
                    else fullViewConfirmOpen = true
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (fullView) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = {
                    Text(
                        stringResource(if (fullView) R.string.inkflow_return_safe_view else R.string.inkflow_view_all),
                        maxLines = 1,
                    )
                },
            )
            AssistChip(
                onClick = { globalMemoryOpen = true },
                leadingIcon = { Icon(Icons.Default.Person, null, Modifier.size(16.dp)) },
                label = { Text(stringResource(R.string.agent_ui_memory_global), maxLines = 1) },
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { historyOpen = true }) {
                Icon(Icons.Default.History, stringResource(R.string.agent_ui_memory_history))
            }
        }

        // Local search bar
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(20.dp),
            placeholder = { Text(stringResource(R.string.p1_hub_search)) },
        )

        // 5 clean memory sections
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BookMemorySection.entries.forEach { section ->
                val count = grouped[section].orEmpty().size
                FilterChip(
                    selected = selectedSection == section,
                    onClick = { selectedSection = section },
                    modifier = Modifier.testTag("memory_section_${section.id}"),
                    label = { Text("${memorySectionLabel(section)} ($count)") },
                )
            }
        }

        statusMessage?.let { msg ->
            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Active / paused background organization tasks
            items(taskRows.filter { it.state.status in setOf("queued", "running", "paused", "failed") }, key = { "task:${it.id}" }) { task ->
                OutlinedCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(R.string.p1_task_status, stringResource(taskStatusString(task.state.status)), (task.state.progress * 100).toInt()),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        LinearProgressIndicator(progress = { task.state.progress.toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (task.state.status in setOf("paused", "failed", "queued")) {
                                TextButton(enabled = !busy, onClick = { runTask(task) }) {
                                    Text(stringResource(if (task.state.status == "failed") R.string.p1_retry else R.string.p1_resume))
                                }
                            }
                            if (task.state.status == "running") {
                                TextButton(onClick = {
                                    scope.launch(Dispatchers.IO) {
                                        tasks.get(book.id, task.id)?.let { tasks.transition(it, ReadingTaskEvent.PAUSE) }
                                    }
                                    activeJob?.cancel()
                                }) { Text(stringResource(R.string.p1_pause)) }
                            }
                            TextButton(onClick = {
                                scope.launch(Dispatchers.IO) {
                                    tasks.get(book.id, task.id)?.let { tasks.transition(it, ReadingTaskEvent.CANCEL) }
                                    reload()
                                }
                                activeJob?.cancel()
                            }) { Text(stringResource(R.string.p1_cancel)) }
                        }
                    }
                }
            }

            if (loading && docs.isEmpty()) {
                item { Text(stringResource(R.string.inkflow_outline_loading), style = MaterialTheme.typography.bodyMedium) }
            } else if (filtered.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = if (isEInk) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        border = if (isEInk) BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null,
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(stringResource(R.string.agent_ui_memory_empty), style = MaterialTheme.typography.bodyMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    enabled = !busy,
                                    onClick = {
                                        val cmd = when (selectedSection) {
                                            BookMemorySection.OVERVIEW -> "/outline"
                                            BookMemorySection.CHARACTERS -> "/characters"
                                            BookMemorySection.REFLECTIONS -> "/notes"
                                            else -> "/summarize"
                                        }
                                        onAskAiWithPrompt(cmd)
                                    },
                                ) {
                                    Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.agent_ui_memory_organize_cta))
                                }
                                OutlinedButton(onClick = {
                                    editorTitle = ""
                                    editorBody = ""
                                    editingSection = selectedSection
                                }) {
                                    Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.agent_ui_memory_add))
                                }
                            }
                        }
                    }
                }
            } else {
                items(filtered, key = { it.id }) { doc ->
                    OutlinedCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = doc.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                if (doc.origin != MemoryOrigin.MARKDOWN_MEMORY) {
                                    AssistChip(
                                        onClick = {},
                                        enabled = false,
                                        label = {
                                            Text(
                                                stringResource(
                                                    if (doc.origin == MemoryOrigin.USER_NOTE) R.string.agent_ui_memory_badge_note
                                                    else R.string.agent_ui_memory_badge_legacy,
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                            )
                                        },
                                    )
                                }
                            }
                            if (doc.markdown.isNotBlank()) {
                                AiMarkdownText(doc.markdown)
                            }
                            if (doc.sources.isNotEmpty() && onOpenSource != null) {
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    doc.sources.take(4).forEachIndexed { idx, src ->
                                        if (src.chapterTitle.isNotBlank() || src.exactQuote.isNotBlank()) {
                                            TextButton(onClick = { onOpenSource(src.toBookMaterialSource()) }) {
                                                Text("[${idx + 1}] ${src.chapterTitle.ifBlank { src.exactQuote.take(20) }}")
                                            }
                                        }
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (doc.origin == MemoryOrigin.MARKDOWN_MEMORY) {
                                    TextButton(onClick = {
                                        editorTitle = doc.title
                                        editorBody = doc.markdown
                                        editingSection = doc.section
                                    }) {
                                        Icon(Icons.Default.Edit, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.agent_ui_edit_before_save))
                                    }
                                }
                                TextButton(onClick = {
                                    onAskAiWithPrompt("结合本地记忆「${doc.title}」，帮我继续深入分析或补充最新已读章节中的关联内容。")
                                }) {
                                    Text(stringResource(R.string.agent_ui_memory_ask_ai))
                                }
                            }
                        }
                    }
                }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                val nativeDoc = filtered.firstOrNull { it.origin == MemoryOrigin.MARKDOWN_MEMORY }
                                editorTitle = nativeDoc?.title.orEmpty()
                                editorBody = nativeDoc?.markdown.orEmpty()
                                editingSection = selectedSection
                            },
                        ) {
                            Icon(Icons.Default.Edit, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.agent_ui_edit_before_save))
                        }
                        FilledTonalButton(
                            enabled = !busy,
                            onClick = {
                                scope.launch {
                                    try {
                                        val plan = withContext(Dispatchers.IO) {
                                            generationService.plan(book, snapshot, NativeBookGenerationKind.WIKI, GenerationScope.READ_BOUNDARY)
                                        }
                                        if (plan.chapterHrefs.isEmpty()) onAskAiWithPrompt("/summarize")
                                        else organizePlan = plan
                                    } catch (_: Exception) {
                                        onAskAiWithPrompt("/summarize")
                                    }
                                }
                            },
                        ) {
                            Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.agent_ui_memory_organize_cta))
                        }
                    }
                }
            }
        }
    }

    // Edit book memory section dialog
    editingSection?.let { section ->
        AlertDialog(
            onDismissRequest = { editingSection = null },
            title = { Text(memorySectionLabel(section)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editorTitle,
                        onValueChange = { editorTitle = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(memorySectionLabel(section)) },
                    )
                    OutlinedTextField(
                        value = editorBody,
                        onValueChange = { editorBody = it },
                        minLines = 6,
                        maxLines = 12,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = editorBody.isNotBlank(),
                    onClick = {
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    memoryStore.saveBookSection(
                                        bookId = book.id,
                                        section = section,
                                        title = editorTitle,
                                        markdown = editorBody,
                                        snapshot = snapshot,
                                        append = false,
                                        userAuthorized = true,
                                    )
                                }
                                editingSection = null
                                statusMessage = context.getString(R.string.agent_ui_memory_saved)
                                reload()
                            } catch (_: Exception) {
                                statusMessage = context.getString(R.string.p1_error)
                            }
                        }
                    },
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { editingSection = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    // Global reader memory editor dialog
    if (globalMemoryOpen) {
        GlobalReaderMemoryDialog(
            store = store,
            onDismiss = { globalMemoryOpen = false },
        )
    }

    // Undo history dialog (30-day conflict-safe undo)
    if (historyOpen) {
        AlertDialog(
            onDismissRequest = { historyOpen = false },
            title = { Text(stringResource(R.string.agent_ui_memory_history)) },
            text = {
                if (history.isEmpty()) {
                    Text(stringResource(R.string.p1_hub_empty))
                } else {
                    LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(history.take(20), key = { it.id }) { record ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        record.title.ifBlank { record.kind },
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(record.status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (record.status == "applied") {
                                    TextButton(onClick = {
                                        scope.launch {
                                            val result = withContext(Dispatchers.IO) { actions.undo(record.id) }
                                            statusMessage = context.localizedUndoResult(result)
                                            reload()
                                        }
                                    }) { Text(stringResource(R.string.agent_ui_undo)) }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { historyOpen = false }) { Text(stringResource(R.string.close)) }
            },
        )
    }

    // Explicit spoiler / full-book view confirmation
    if (fullViewConfirmOpen) {
        AlertDialog(
            onDismissRequest = { fullViewConfirmOpen = false },
            title = { Text(stringResource(R.string.inkflow_view_all)) },
            text = { Text(stringResource(R.string.inkflow_view_all_warning)) },
            confirmButton = {
                TextButton(onClick = {
                    onViewAuthorizationChange(BookViewAuthorization(book.id, true))
                    fullViewConfirmOpen = false
                }) { Text(stringResource(R.string.inkflow_view_all)) }
            },
            dismissButton = {
                TextButton(onClick = { fullViewConfirmOpen = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    // Batch generation confirmation
    organizePlan?.let { pending ->
        AlertDialog(
            onDismissRequest = { organizePlan = null },
            title = { Text(stringResource(R.string.agent_ui_memory_organize_cta)) },
            text = {
                Text(stringResource(R.string.inkflow_generation_size, pending.estimatedCharacters))
            },
            confirmButton = {
                TextButton(onClick = {
                    val chosen = pending
                    organizePlan = null
                    scope.launch {
                        try {
                            val task = withContext(Dispatchers.IO) {
                                generationService.create(chosen, userAuthorized = true, scopeAuthorized = chosen.scope != GenerationScope.READ_BOUNDARY)
                            }
                            runTask(task)
                        } catch (_: Exception) {
                            statusMessage = context.getString(R.string.p1_error)
                        }
                    }
                }) { Text(stringResource(R.string.p1_generate_start)) }
            },
            dismissButton = {
                TextButton(onClick = { organizePlan = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
fun GlobalReaderMemoryDialog(
    store: BookStore?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val memoryStore = remember(context, store) { NativeLocalMemoryStore(context, store) }
    var memory by remember { mutableStateOf(memoryStore.loadGlobalMemory()) }
    var draft by remember(memory.updatedAt) { mutableStateOf(memory.markdown) }
    var errorText by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.84f),
            shape = RoundedCornerShape(18.dp),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.agent_ui_memory_global_title), style = MaterialTheme.typography.titleLarge)
                Text(
                    stringResource(R.string.agent_ui_memory_global_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (memory.confirmedPreferences.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            memory.confirmedPreferences.forEach { pref ->
                                Text("• $pref", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        if (it.length <= GlobalReaderMemory.MAX_CHARS) {
                            draft = it
                            errorText = null
                        }
                    },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    placeholder = { Text("# Reading Profile\n- Prefer concise explanations...\n- Focus on ...") },
                )
                errorText?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = {
                        scope.launch {
                            try {
                                memory = withContext(Dispatchers.IO) { memoryStore.saveGlobalMemory(draft, append = false) }
                                onDismiss()
                            } catch (e: Exception) {
                                errorText = e.message ?: context.getString(R.string.p1_error)
                            }
                        }
                    }) { Text(stringResource(R.string.save)) }
                }
            }
        }
    }
}
