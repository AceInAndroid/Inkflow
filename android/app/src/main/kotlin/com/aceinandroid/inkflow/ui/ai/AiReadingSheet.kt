package com.aceinandroid.inkflow.ui.ai

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.StoredBook
import com.aceinandroid.inkflow.R
import com.aceinandroid.inkflow.ai.*
import com.aceinandroid.inkflow.core.*
import com.aceinandroid.inkflow.core.ai.*
import com.aceinandroid.inkflow.ui.localization.localizedAiProvider
import com.aceinandroid.inkflow.ui.localization.localizedSkillTitle
import com.aceinandroid.inkflow.ui.localization.localizedSkillSummary
import kotlinx.coroutines.*
import java.util.UUID

/** A source lookup cannot outlive the user action that authorized its navigation. */
internal class QueryBackSourceNavigation(private val scope: CoroutineScope) {
    private var revision = 0L
    private var pending: Job? = null

    fun invalidate() {
        revision++
        pending?.cancel()
        pending = null
    }

    fun <T> open(resolve: suspend () -> T, deliver: (T) -> Unit): Job {
        invalidate()
        val requestedRevision = revision
        return scope.launch {
            val result = resolve()
            currentCoroutineContext().ensureActive()
            if (revision == requestedRevision) deliver(result)
        }.also { pending = it }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiReadingSheet(
    bookId: Long,
    snapshot: ReadingContextSnapshot,
    initialQuickAction: AiQuickAction?,
    onSaveToNotes: (title: String, content: String, quote: String?, source: ReadingContextSnapshot) -> Unit,
    onDismiss: () -> Unit,
    book: StoredBook? = null,
    store: BookStore? = null,
    docked: Boolean = false,
    initialTranslation: com.aceinandroid.inkflow.core.translate.TranslationRequest? = null,
    visible: Boolean = true,
    panelWidth: Float = 400f,
    onPanelWidthChange: (Float) -> Unit = {},
    onOpenSource: ((BookMaterialSource) -> Unit)? = null,
    openMaterialsRequest: Int = 0,
    openMaterialsAsOutline: Boolean = false,
    queryBackState: QueryBackState? = null,
    onOpenQueryBackSource: ((BookMaterialSource, QueryBackAiAnchor) -> Unit)? = null,
    onQueryBackInvalidated: () -> Unit = {},
    readingSessionId: String? = null,
) {
    val context = LocalContext.current
    val aiStore = remember(context) { NativeAiStore(context) }
    val sessions = remember(store) { store?.let(::AiSessionRepository) }
    val gateway = remember(context, store) { NativeAiGateway(context, store) }
    val scope = rememberCoroutineScope()
    val taskJobState = remember(bookId) { mutableStateOf<Job?>(null) }
    val preferChinese = LocalConfiguration.current.locales[0].language.startsWith("zh")
    var config by remember { mutableStateOf(aiStore.loadConfig()) }
    var sessionList by remember(bookId) { mutableStateOf(sessions?.list(bookId).orEmpty()) }
    var activeId by remember(bookId) { mutableStateOf(aiStore.activeSession(bookId)?.takeIf { id -> sessionList.any { it.id == id } } ?: sessionList.firstOrNull()?.id) }
    // Session creation must keep the same state object captured by the streaming callback.
    // Existing session changes load messages explicitly in the session picker below.
    var messages by remember(bookId) { mutableStateOf(activeId?.let { sessions?.loadMessages(bookId, it) } ?: aiStore.loadMessages(bookId)) }
    var agentId by remember(bookId) { mutableStateOf(aiStore.agentForBook(bookId).id) }
    var agentOpen by remember { mutableStateOf(false) }
    var skillId by remember(bookId) { mutableStateOf(sessionList.firstOrNull { it.id == activeId }?.skillId ?: aiStore.skillForBook(bookId).id) }
    var executionStage by remember { mutableStateOf<AiExecutionStage?>(null) }
    var draft by rememberSaveable(bookId) { mutableStateOf("") }
    var streaming by remember { mutableStateOf(false) }
    var nextOutputStructure by rememberSaveable(bookId, readingSessionId) { mutableStateOf<String?>(null) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var settingsOpen by remember { mutableStateOf(false) }
    var sessionsOpen by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var renameTitle by remember { mutableStateOf("") }
    var renameSessionId by remember(bookId) { mutableStateOf<String?>(null) }
    var skillOpen by remember { mutableStateOf(false) }
    var bookTab by rememberSaveable(bookId) { mutableStateOf(false) }
    val outlineModeState = rememberSaveable(bookId) { mutableStateOf(false) }
    val hubListState = key(bookId) { rememberLazyListState() }
    val hubQueryState = rememberSaveable(bookId) { mutableStateOf("") }
    var closurePolicies by rememberSaveable { mutableStateOf(mapOf<String, String>()) }
    var consumedMaterialsRequest by rememberSaveable(bookId) { mutableIntStateOf(0) }
    LaunchedEffect(bookId, openMaterialsRequest) {
        if (openMaterialsRequest > 0 && openMaterialsRequest != consumedMaterialsRequest) {
            consumedMaterialsRequest = openMaterialsRequest
            bookTab = true
            outlineModeState.value = openMaterialsAsOutline
        }
    }
    var expanded by rememberSaveable(bookId) { mutableStateOf(false) }
    var allContentForNextSend by remember(bookId) { mutableStateOf(false) }
    var viewAuthorization by remember(bookId) { mutableStateOf<BookViewAuthorization?>(null) }
    val fullView = viewAuthorization?.let { it.bookId == bookId && it.userConfirmed } == true
    var usage by remember { mutableStateOf("") }
    var requestError by remember { mutableStateOf<String?>(null) }
    var autoActionConsumed by remember(initialQuickAction) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val selectedQuestionSkill = aiStore.skills().find(skillId)
    val questionScope = ReadingQuestionScope(bookId, snapshot, agentId, selectedQuestionSkill)
    var questionAnswer by remember(questionScope) { mutableStateOf<ReadingQuestionAnswer?>(null) }
    val suggestedQuestions = ReadingQuestionSuggestions.generate(questionScope, activeId, questionAnswer)
    // Keep the originating conversation visible during a source excursion. New sends still use snapshot.
    val queryBackAnchor = queryBackState?.takeIf { it.bookId == bookId }?.origin?.ai
        ?.takeIf { it.bookId == bookId && it.sessionId == activeId }
    val displaySnapshot = queryBackAnchor?.snapshot ?: snapshot
    var pendingQueryBackScroll by remember(bookId) { mutableStateOf<QueryBackAiAnchor?>(null) }
    val restoreRequest = queryBackState?.takeIf { it.bookId == bookId }?.restoreRequest
    LaunchedEffect(bookId, restoreRequest) {
        val anchor = restoreRequest?.anchor?.takeIf { it.bookId == bookId }
        if (anchor == null) {
            pendingQueryBackScroll = null
            return@LaunchedEffect
        }
        if (anchor.sessionId != activeId) {
            val session = sessions?.list(bookId)?.firstOrNull { it.id == anchor.sessionId }
            if (anchor.sessionId != null && session == null) {
                requestError = context.getString(R.string.inkflow_query_back_unavailable)
                onQueryBackInvalidated()
                return@LaunchedEffect
            }
            activeJob?.cancelAndJoin()
            activeId = anchor.sessionId
            anchor.sessionId?.let { aiStore.setActiveSession(bookId, it) }
            messages = anchor.sessionId?.let { sessions?.loadMessages(bookId, it) } ?: aiStore.loadMessages(bookId)
            skillId = session?.skillId ?: aiStore.skillForBook(bookId).id
        }
        draft = anchor.draft
        bookTab = anchor.bookTab
        expanded = anchor.expanded
        pendingQueryBackScroll = anchor
    }
    val visibleMessages = messages.filter { it.visibleFromProgress in 0..(if (fullView) 100 else displaySnapshot.progressPercent) &&
        it.sourceProgress.isFinite() && it.sourceProgress in 0.0..(if (fullView) 1.0 else displaySnapshot.readingProgress) &&
        (fullView || displaySnapshot.chapterIndex < 0 || (it.chapterIndex >= 0 && (it.chapterIndex < displaySnapshot.chapterIndex ||
            it.chapterIndex == displaySnapshot.chapterIndex && it.readOffset in 0..displaySnapshot.readOffset))) }

    val sourceNavigation = remember(bookId) { QueryBackSourceNavigation(scope) }
    val latestVisible by rememberUpdatedState(visible)
    val latestSourceSnapshot by rememberUpdatedState(displaySnapshot)
    val latestSessionId by rememberUpdatedState(activeId)
    fun openSource(source: BookMaterialSource, messageId: String? = null) {
        val currentStore = store ?: return
        val grant = viewAuthorization
        val anchor = QueryBackAiAnchor(bookId, displaySnapshot, activeId, messageId, draft,
            listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset,
            visibleMessages.getOrNull(listState.firstVisibleItemIndex)?.id, bookTab, expanded,
            queryBackAnchor?.navigationAuthorization,
            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == messageId }?.offset)
        sourceNavigation.open(resolve = {
            withContext(Dispatchers.IO) {
                val resolver = NativeBookSourceResolver(currentStore)
                val authorization = anchor.navigationAuthorization
                    ?: resolver.captureNavigationAuthorization(bookId, anchor.snapshot)
                resolver.resolve(bookId, source, anchor.snapshot, grant, authorization) to
                    anchor.copy(navigationAuthorization = authorization)
            }
        }, deliver = { (verified, authorizedAnchor) ->
            // Ignore a late result after dismissal, a new selection/session or another source click.
            if (!latestVisible || latestSourceSnapshot != anchor.snapshot || latestSessionId != anchor.sessionId) return@open
            if (verified != null && grant == viewAuthorization) {
                if (onOpenQueryBackSource != null) onOpenQueryBackSource(verified, authorizedAnchor)
                else onOpenSource?.invoke(verified)
            } else {
                requestError = context.getString(R.string.inkflow_ai_invalid_source)
            }
        })
    }

    fun persist(id: String?, current: List<AiChatMessage>, frozen: ReadingContextSnapshot, skill: String, selected: AiProviderConfig) {
        if (id != null && sessions != null) {
            sessions.save(bookId, id, current, skill, frozen, selected.providerType.name, selected.model)
            aiStore.clearMessages(bookId)
        } else aiStore.saveMessages(bookId, current)
    }
    fun sendPrompt(prompt: String, workload: String = "reading.chat", useAllContent: Boolean = false,
        outputStructure: ReadingOutputStructure? = null) {
        if (prompt.isBlank() || streaming) return
        if (!snapshot.selectionWithinBoundary) { requestError = context.getString(R.string.ai_selection_boundary); return }
        requestError = null
        if (!config.isConfigured) { settingsOpen = true; return }
        sourceNavigation.invalidate()
        onQueryBackInvalidated()
        val frozen = snapshot.copy()
        val selectedConfig = config
        val selectedSkill = skillId
        val selectedAgent = agentId
        val selectedStructure = outputStructure.takeIf { workload in setOf("reading.chat", "reading.explain") }
        val requestView = viewAuthorization.takeIf { useAllContent && workload in setOf("reading.chat", "reading.explain") }
        allContentForNextSend = false
        val sourceBoundary = if (requestView != null) 1.0 else frozen.readingProgress
        val sourcePercent = if (requestView != null) 100 else frozen.progressPercent
        val history = messages
        var id = activeId
        if (id == null && sessions != null) {
            val session = sessions.create(bookId, prompt.take(40), frozen)
            id = session.id
            activeId = id
            aiStore.setActiveSession(bookId, id)
            sessionList = sessions.list(bookId)
        }
        val requestSession = id
        val user = AiChatMessage(UUID.randomUUID().toString(), AiRole.USER, prompt.trim(), frozen.selectedText,
            System.currentTimeMillis(), visibleFromProgress = sourcePercent, chapterIndex = frozen.chapterIndex, readOffset = frozen.readOffset, sourceChapterTitle = frozen.chapterTitle, sourceProgress = sourceBoundary)
        val assistant = AiChatMessage(UUID.randomUUID().toString(), AiRole.ASSISTANT, "", quote = frozen.selectedText, timestampMs = System.currentTimeMillis(),
            visibleFromProgress = sourcePercent, chapterIndex = frozen.chapterIndex, readOffset = frozen.readOffset, sourceChapterTitle = frozen.chapterTitle, sourceProgress = sourceBoundary)
        messages = history + user + assistant
        persist(requestSession, messages, frozen, selectedSkill, selectedConfig)
        draft = ""
        nextOutputStructure = null
        questionAnswer = null
        streaming = true
        activeJob = scope.launch {
            val buffer = StringBuilder()
            try {
                val result = gateway.executeWithEvents(AiRequest(UUID.randomUUID().toString(), workload, frozen, user.content,
                    history, selectedSkill, preferChinese, userAuthorized = true, bookId = bookId, bookViewAuthorization = requestView, agentId = selectedAgent,
                    outputStructure = selectedStructure, readingSessionId = readingSessionId), onEvent = { event ->
                    when (event) {
                        is AiResponseEvent.Status -> executionStage = event.stage
                        is AiResponseEvent.Citation -> messages = messages.map { if (it.id == assistant.id)
                            it.copy(citations = (it.citations + event.citation).distinctBy { citation -> citation.id }) else it }
                        else -> Unit
                    }
                }) { delta ->
                    buffer.append(delta)
                    messages = messages.map { if (it.id == assistant.id) it.copy(content = buffer.toString()) else it }
                }
                if (requestView == null) {
                    questionAnswer = ReadingQuestionAnswer(questionScope, requestSession,
                        assistant.copy(content = buffer.toString()))
                }
                usage = "${result.usage.input} + ${result.usage.output}${if (result.usage.estimated) " ≈" else ""}"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                messages = messages.map { if (it.id == assistant.id) it.copy(content = buffer.toString() + "\n[${context.getString(R.string.localization_ai_request_failed)}]", isError = true) else it }
                draft = prompt
            } finally {
                persist(requestSession, messages, frozen, selectedSkill, selectedConfig)
                sessionList = sessions?.list(bookId).orEmpty()
                streaming = false
                executionStage = null
                activeJob = null
            }
        }
    }
    // Quick actions originate from an explicit selection command, never a reading event.
    LaunchedEffect(initialQuickAction, initialTranslation, visible) {
        if (visible && initialQuickAction != null && !autoActionConsumed) {
            autoActionConsumed = true
            draft = initialTranslation?.let { "Translate from ${it.sourceLanguage} to ${it.targetLanguage}. Preserve meaning, paragraph structure and terminology. Return the translation of this selected passage:\n\n${it.text}" }
                ?: AiReadingPrompts.quickActionPrompt(initialQuickAction, snapshot, preferChinese)
        }
    }
    DisposableEffect(bookId) { onDispose { activeJob?.cancel(); sourceNavigation.invalidate() } }
    LaunchedEffect(visible, pendingQueryBackScroll, visibleMessages.size) {
        val anchor = pendingQueryBackScroll ?: return@LaunchedEffect
        if (!visible) return@LaunchedEffect
        anchor.scrollPosition(visibleMessages.map { it.id })?.let { (index, offset) ->
            listState.scrollToItem(index, offset)
        }
        pendingQueryBackScroll = null
    }
    // Only a newly appended message follows the tail. Reopening/filtering/layout changes keep scroll.
    var previousMessageIds by remember(bookId, activeId) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(messages.lastOrNull()?.id, activeId) {
        val appended = messages.lastOrNull()?.id?.let { it !in previousMessageIds } == true
        previousMessageIds = messages.map { it.id }.toSet()
        if (appended && pendingQueryBackScroll == null && restoreRequest == null && visibleMessages.isNotEmpty())
            listState.scrollToItem(visibleMessages.lastIndex)
    }

    val keyboardController = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val latestWidth by rememberUpdatedState(panelWidth)
    val resizePanel by rememberUpdatedState(onPanelWidthChange)
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    BackHandler(enabled = visible && docked) {
        if (imeVisible) keyboardController?.hide() else onDismiss()
    }
    LaunchedEffect(visible) {
        if (!visible) { viewAuthorization = null; allContentForNextSend = false }
    }
    if (!visible) return

    // Short screens need room for translated controls and the composer below the header.
    val compactHeight = LocalConfiguration.current.screenHeightDp < 720
    val panel: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().fillMaxHeight(if (docked || expanded) 1f else .90f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            requestError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ai_assistant), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (!docked) IconButton(onClick = { expanded = !expanded }) { Icon(Icons.Default.OpenInFull, stringResource(R.string.ai_expand)) }
                IconButton(onClick = { settingsOpen = true }) { Icon(Icons.Default.Settings, stringResource(R.string.ai_settings)) }
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, stringResource(R.string.close)) }
            }
            if (book != null && store != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !bookTab, onClick = { bookTab = false }, label = { Text(stringResource(R.string.localization_ai_label)) })
                    FilterChip(selected = bookTab, onClick = { bookTab = true }, label = { Text(stringResource(R.string.ai_book_hub)) })
                }
            }
            if (bookTab && book != null && store != null) {
                BookHubContent(book, store, snapshot, { openSource(it) }, viewAuthorization, { viewAuthorization = it }, scope, taskJobState,
                    closurePolicyId = closurePolicies[bookId.toString()] ?: "fiction.immersion",
                    onClosurePolicyChange = { closurePolicies = closurePolicies + (bookId.toString() to it) },
                    outlineModeState = outlineModeState, contentListState = hubListState, contentQueryState = hubQueryState)
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(modifier = Modifier.weight(1f), enabled = !streaming, onClick = { sessionsOpen = true }) {
                        Text(sessionList.firstOrNull { it.id == activeId }?.title?.take(20) ?: stringResource(R.string.ai_new_session), maxLines = 1)
                    }
                    TextButton(modifier = Modifier.weight(1f), enabled = !streaming, onClick = { skillOpen = true }) {
                        Text(aiStore.skills().find(skillId)?.let { localizedSkillTitle(it) } ?: stringResource(R.string.ai_skill))
                    }
                    if (usage.isNotBlank()) Text(usage, style = MaterialTheme.typography.labelSmall)
                }
                TextButton(onClick = { agentOpen = true }, enabled = !streaming) { Text(agentTitle(agentId)) }
                if (fullView) {
                    Text(stringResource(R.string.inkflow_all_content_active), color = MaterialTheme.colorScheme.error)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = allContentForNextSend, onCheckedChange = { allContentForNextSend = it }, enabled = !streaming)
                        Text(stringResource(R.string.inkflow_ai_send_all_once), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (!config.isConfigured) Text(stringResource(R.string.ai_settings_summary), style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AiQuickAction.entries.forEach { action ->
                        val label = when(action) {
                            AiQuickAction.EXPLAIN_SELECTION -> R.string.ai_explain
                            AiQuickAction.TRANSLATE_SELECTION -> R.string.ai_translate
                            AiQuickAction.SUMMARIZE_CHAPTER -> R.string.ai_summarize_chapter
                            AiQuickAction.KEY_TAKEAWAYS -> R.string.ai_key_takeaways
                        }
                        AssistChip(enabled = !streaming, onClick = {
                            sendPrompt(AiReadingPrompts.quickActionPrompt(action, snapshot, preferChinese), if (action == AiQuickAction.TRANSLATE_SELECTION) "reading.translate" else "reading.chat")
                        }, label = { Text(stringResource(label)) })
                    }
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(visibleMessages, key = { it.id }) { message ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(if (message.role == AiRole.USER) stringResource(R.string.ai_you) else stringResource(R.string.localization_ai_label), style = MaterialTheme.typography.labelSmall)
                                message.quote?.takeIf(String::isNotBlank)?.let { Text(it.take(400), style = MaterialTheme.typography.bodySmall) }
                                androidx.compose.foundation.text.selection.SelectionContainer { AiMarkdownText(message.content) }
                                message.citations.filter { citation -> citation.bookId == bookId &&
                                    (fullView || citation.source.progress <= displaySnapshot.readingProgress) }.forEachIndexed { index, citation ->
                                    TextButton(onClick = { openSource(citation.source, message.id) }) {
                                        Text("[${index + 1}] ${citation.source.chapterTitle}")
                                    }
                                }
                                if (message.role == AiRole.ASSISTANT && message.content.isNotBlank() && !message.isError && !streaming && message.sourceProgress <= snapshot.readingProgress) {
                                    TextButton(onClick = { onSaveToNotes(message.sourceChapterTitle.ifBlank { snapshot.bookTitle }, message.content, message.quote,
                                            snapshot.copy(chapterTitle = message.sourceChapterTitle, selectedText = message.quote, precedingContext = "",
                                                progressPercent = message.visibleFromProgress, readingProgress = message.sourceProgress,
                                                chapterIndex = message.chapterIndex, readOffset = message.readOffset)) }) {
                                        Text(stringResource(R.string.ai_save_to_notes))
                                    }
                                }
                            }
                        }
                    }
                    if (!streaming && suggestedQuestions.isNotEmpty()) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(stringResource(if (suggestedQuestions.firstOrNull()?.kind == ReadingQuestionKind.ANSWER_EXPLANATION)
                                    R.string.inkflow_questions_follow_up else R.string.inkflow_questions_suggested),
                                    style = MaterialTheme.typography.labelMedium)
                                suggestedQuestions.forEach { suggestion ->
                                    val question = readingQuestionText(suggestion, selectedQuestionSkill)
                                    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                                        draft = question
                                        sendPrompt(question)
                                    }) { Text(question) }
                                }
                            }
                        }
                    }
                }
                if (streaming) {
                    executionStage?.let { Text(stringResource(when (it) {
                        AiExecutionStage.READING_MATERIALS -> R.string.inkflow_ai_reading_materials
                        AiExecutionStage.CONTEXT_READY -> R.string.inkflow_ai_context_ready
                        AiExecutionStage.GENERATING -> R.string.inkflow_ai_generating
                        AiExecutionStage.VALIDATING_SOURCES -> R.string.inkflow_ai_verifying_sources
                    }), style = MaterialTheme.typography.labelSmall) }
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                snapshot.selectedText?.takeIf { it.isNotBlank() }?.let { Text(it.take(300), style = MaterialTheme.typography.bodySmall) }
                if (initialQuickAction != AiQuickAction.TRANSLATE_SELECTION) {
                    Text(stringResource(R.string.reader_output_once), style = MaterialTheme.typography.labelSmall)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        ReadingOutputStructure.entries.forEach { option ->
                            FilterChip(selected = nextOutputStructure == option.choice, enabled = !streaming,
                                modifier = Modifier.testTag("reader_output_${option.choice}"),
                                onClick = { nextOutputStructure = option.choice.takeUnless { nextOutputStructure == it } },
                                label = { Text(stringResource(if (option == ReadingOutputStructure.BULLETS)
                                    R.string.reader_preferences_bullets else R.string.reader_preferences_prose)) })
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = draft, onValueChange = { draft = it }, modifier = Modifier.weight(1f), maxLines = 3,
                        placeholder = { Text(stringResource(R.string.ai_ask_placeholder)) })
                    if (streaming) IconButton(onClick = { activeJob?.cancel() }) { Icon(Icons.Default.Stop, stringResource(R.string.ai_stop)) }
                    else IconButton(enabled = draft.isNotBlank(), onClick = { sendPrompt(draft, if (initialQuickAction == AiQuickAction.TRANSLATE_SELECTION) "reading.translate" else "reading.chat",
                        allContentForNextSend, ReadingOutputStructure.entries.firstOrNull { it.choice == nextOutputStructure }) }) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.ai_send)) }
                }
            }
        }
    }
    if (docked) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
            Surface(Modifier.width(panelWidth.dp).fillMaxHeight(), tonalElevation = 4.dp) {
                Box {
                    panel()
                    Box(Modifier.align(Alignment.CenterStart).width(12.dp).fillMaxHeight().pointerInput(density) {
                        detectHorizontalDragGestures { change, amount ->
                            change.consume()
                            resizePanel((latestWidth - amount / density.density).coerceIn(380f, 440f))
                        }
                    })
                }
            }
        }
    } else ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), content = { panel() })

    if (settingsOpen) AiSettingsScreen(onDismiss = { config = aiStore.loadConfig(); settingsOpen = false }, bookStore = store)
    if (agentOpen) AlertDialog(onDismissRequest = { agentOpen = false }, title = { Text(stringResource(R.string.inkflow_agents_title)) }, text = {
        Column { ReadingAgentRegistry().available.forEach { agent -> TextButton(onClick = {
            aiStore.setAgentForBook(bookId, agent.id)
            agentId = agent.id; skillId = aiStore.skillForBook(bookId, agent.id).id; agentOpen = false
        }) { Text(agentTitle(agent.id)) } } }
    }, confirmButton = { TextButton(onClick = { agentOpen = false }) { Text(stringResource(R.string.close)) } })
    if (skillOpen) AlertDialog(onDismissRequest = { skillOpen = false }, title = { Text(stringResource(R.string.ai_skill)) }, text = {
        LazyColumn { items(aiStore.skills().skills) { skill -> TextButton(onClick = { skillId = skill.id; aiStore.setSkillForBook(bookId, skill.id, agentId); skillOpen = false }) { Column { Text(localizedSkillTitle(skill)); Text(localizedSkillSummary(skill), style = MaterialTheme.typography.bodySmall) } } } }
    }, confirmButton = { TextButton(onClick = { skillOpen = false }) { Text(stringResource(R.string.close)) } })
    if (sessionsOpen) AlertDialog(onDismissRequest = { sessionsOpen = false }, title = { Text(stringResource(R.string.ai_sessions)) }, text = {
        LazyColumn {
            item { TextButton(onClick = { activeId = null; messages = emptyList(); skillId = "reading.general"; sessionsOpen = false }) { Text(stringResource(R.string.ai_new_session)) } }
            items(sessionList, key = { it.id }) { session ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(modifier = Modifier.weight(1f), onClick = {
                        activeId = session.id; aiStore.setActiveSession(bookId, session.id); messages = sessions?.loadMessages(bookId, session.id).orEmpty()
                        skillId = session.skillId; sessionsOpen = false
                    }) { Text(session.title.ifBlank { session.id.take(8) }, maxLines = 2) }
                    IconButton(onClick = { renameSessionId = session.id; renameTitle = session.title; renameOpen = true }) { Icon(Icons.Default.Edit, stringResource(R.string.ai_rename_session)) }
                    IconButton(onClick = {
                        sessions?.delete(bookId, session.id); sessionList = sessions?.list(bookId).orEmpty()
                        if (activeId == session.id) { activeId = null; messages = emptyList(); skillId = "reading.general" }
                    }) { Icon(Icons.Default.Delete, stringResource(R.string.ai_delete_item)) }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { sessionsOpen = false }) { Text(stringResource(R.string.close)) } })
    if (renameOpen) AlertDialog(onDismissRequest = { renameOpen = false }, title = { Text(stringResource(R.string.ai_rename_session)) }, text = {
        OutlinedTextField(renameTitle, { renameTitle = it }, singleLine = true)
    }, confirmButton = { TextButton(enabled = renameTitle.isNotBlank(), onClick = {
        renameSessionId?.let { sessions?.rename(bookId, it, renameTitle) }; sessionList = sessions?.list(bookId).orEmpty(); renameOpen = false
    }) { Text(stringResource(R.string.save)) } }, dismissButton = { TextButton(onClick = { renameOpen = false }) { Text(stringResource(R.string.cancel)) } })
}
@Composable
fun AiProviderConfigDialog(
    initial: AiProviderConfig,
    onDismiss: () -> Unit,
    onSave: (AiProviderConfig) -> Unit,
) {
    var provider by remember(initial) { mutableStateOf(initial.providerType) }
    var baseUrl by remember(initial) { mutableStateOf(initial.baseUrl) }
    var apiKey by remember(initial) { mutableStateOf(initial.apiKey) }
    var model by remember(initial) { mutableStateOf(initial.model) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ai_settings)) },
        text = {
            Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.ai_provider), style = MaterialTheme.typography.labelMedium)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AiProviderType.entries.forEach { entry ->
                        FilterChip(
                            selected = provider == entry,
                            onClick = {
                                provider = entry
                                baseUrl = entry.defaultBaseUrl
                                model = entry.defaultModel
                            },
                            label = { Text(localizedAiProvider(entry)) },
                        )
                    }
                }
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text(stringResource(R.string.ai_base_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text(stringResource(R.string.ai_model)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text(stringResource(R.string.ai_api_key)) },
                    minLines = 2,
                    maxLines = 4,
                    supportingText = { Text(stringResource(R.string.ai_keys_hint)) },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(AiProviderConfig(provider, baseUrl.trim(), apiKey.trim(), model.trim(), initial.temperature))
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun agentTitle(id: String): String = stringResource(when (id) {
    "agent.story" -> R.string.inkflow_agents_story
    "agent.background" -> R.string.inkflow_agents_background
    "agent.argument" -> R.string.inkflow_agents_argument
    "agent.language" -> R.string.inkflow_agents_language
    "agent.coach" -> R.string.inkflow_agents_coach
    else -> R.string.inkflow_agents_general
})

@Composable
private fun readingQuestionText(question: ReadingQuestionSuggestion, skill: ReadingSkill?): String {
    val resource = when (question.kind) {
        ReadingQuestionKind.GENERAL -> R.string.inkflow_questions_general
        ReadingQuestionKind.PASSAGE -> R.string.inkflow_questions_passage
        ReadingQuestionKind.CHAPTER -> R.string.inkflow_questions_chapter
        ReadingQuestionKind.CHARACTERS -> R.string.inkflow_questions_characters
        ReadingQuestionKind.BACKGROUND -> R.string.inkflow_questions_background
        ReadingQuestionKind.ARGUMENT -> R.string.inkflow_questions_argument
        ReadingQuestionKind.LANGUAGE -> R.string.inkflow_questions_language
        ReadingQuestionKind.METHOD -> R.string.inkflow_questions_method
        ReadingQuestionKind.ANSWER_EXPLANATION -> R.string.inkflow_questions_answer_explanation
        ReadingQuestionKind.ANSWER_EVIDENCE -> R.string.inkflow_questions_evidence
    }
    val subject = if (question.kind == ReadingQuestionKind.METHOD && question.subject.isBlank())
        skill?.let { localizedSkillSummary(it) }.orEmpty() else question.subject
    return stringResource(resource, subject)
}
