package com.aceinandroid.inkflow.ui.ai

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.R
import com.aceinandroid.inkflow.StoredBook
import com.aceinandroid.inkflow.ai.*
import com.aceinandroid.inkflow.core.*
import com.aceinandroid.inkflow.core.ai.*
import com.aceinandroid.inkflow.ui.localization.localizedAiProvider
import com.aceinandroid.inkflow.ui.localization.localizedUndoResult
import com.aceinandroid.inkflow.ui.theme.LocalEInkConfig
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

/**
 * Unified Claude Code / Codex style reading AI workspace.
 * Two clean tabs:
 * 1. AI Assistant: multi-step tool-calling agent conversation with collapsible tool traces,
 *    inline source citations (QueryBack), interactive memory/note/quiz proposals, and `/` commands.
 * 2. Book Memory: unified local Markdown memory (Outline, Characters, Concepts, Questions, Notes)
 *    plus Global Reader Memory, 30-day undo history, and legacy Wiki/Atlas read-only compatibility.
 */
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
    val isEInk = LocalEInkConfig.current.enabled
    val aiStore = remember(context) { NativeAiStore(context) }
    val memoryStore = remember(context, store) { NativeLocalMemoryStore(context, store) }
    val sessions = remember(store) { store?.let(::AiSessionRepository) }
    val gateway = remember(context, store) { NativeAiGateway(context, store) }
    val scope = rememberCoroutineScope()
    val taskJobState = remember(bookId) { mutableStateOf<Job?>(null) }
    val preferChinese = LocalConfiguration.current.locales[0].language.startsWith("zh")

    var config by remember { mutableStateOf(aiStore.loadConfig()) }
    var sessionList by remember(bookId) { mutableStateOf(sessions?.list(bookId).orEmpty()) }
    var activeId by remember(bookId) {
        mutableStateOf(
            aiStore.activeSession(bookId)?.takeIf { id -> sessionList.any { it.id == id } }
                ?: sessionList.firstOrNull()?.id,
        )
    }
    var messages by remember(bookId) {
        mutableStateOf(activeId?.let { sessions?.loadMessages(bookId, it) } ?: aiStore.loadMessages(bookId))
    }
    var skillId by remember(bookId) {
        mutableStateOf(sessionList.firstOrNull { it.id == activeId }?.skillId ?: aiStore.skillForBook(bookId).id)
    }
    var activeToolLabel by remember { mutableStateOf<String?>(null) }
    var executionStage by remember { mutableStateOf<AiExecutionStage?>(null) }
    var draft by rememberSaveable(bookId) { mutableStateOf("") }
    var quoteDismissed by remember(bookId, snapshot.selectedText) { mutableStateOf(false) }
    var streaming by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var settingsOpen by remember { mutableStateOf(false) }
    var sessionsOpen by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var renameTitle by remember { mutableStateOf("") }
    var renameSessionId by remember(bookId) { mutableStateOf<String?>(null) }
    var bookTab by rememberSaveable(bookId) { mutableStateOf(false) }
    var initialMemorySection by rememberSaveable(bookId) { mutableStateOf(BookMemorySection.OVERVIEW) }
    val memoryListState = key(bookId) { rememberLazyListState() }
    var consumedMaterialsRequest by rememberSaveable(bookId) { mutableIntStateOf(0) }
    LaunchedEffect(bookId, openMaterialsRequest) {
        if (openMaterialsRequest > 0 && openMaterialsRequest != consumedMaterialsRequest) {
            consumedMaterialsRequest = openMaterialsRequest
            bookTab = true
            initialMemorySection = if (openMaterialsAsOutline) BookMemorySection.OVERVIEW else BookMemorySection.CHARACTERS
        }
    }

    var expanded by rememberSaveable(bookId) { mutableStateOf(false) }
    var allContentForNextSend by remember(bookId) { mutableStateOf(false) }
    var viewAuthorization by remember(bookId) { mutableStateOf<BookViewAuthorization?>(null) }
    val fullView = viewAuthorization?.let { it.bookId == bookId && it.userConfirmed } == true
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var requestError by remember { mutableStateOf<String?>(null) }
    var autoActionConsumed by remember(initialQuickAction) { mutableStateOf(false) }
    val listState = rememberLazyListState()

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

    val visibleMessages = messages.filter {
        it.visibleFromProgress in 0..(if (fullView) 100 else displaySnapshot.progressPercent) &&
            it.sourceProgress.isFinite() && it.sourceProgress in 0.0..(if (fullView) 1.0 else displaySnapshot.readingProgress) &&
            (fullView || displaySnapshot.chapterIndex < 0 || (it.chapterIndex >= 0 && (it.chapterIndex < displaySnapshot.chapterIndex ||
                it.chapterIndex == displaySnapshot.chapterIndex && it.readOffset in 0..displaySnapshot.readOffset)))
    }

    val sourceNavigation = remember(bookId) { QueryBackSourceNavigation(scope) }
    val latestVisible by rememberUpdatedState(visible)
    val latestSourceSnapshot by rememberUpdatedState(displaySnapshot)
    val latestSessionId by rememberUpdatedState(activeId)

    fun openSource(source: BookMaterialSource, messageId: String? = null) {
        val currentStore = store ?: return
        val grant = viewAuthorization
        val anchor = QueryBackAiAnchor(
            bookId, displaySnapshot, activeId, messageId, draft,
            listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset,
            visibleMessages.getOrNull(listState.firstVisibleItemIndex)?.id, bookTab, expanded,
            queryBackAnchor?.navigationAuthorization,
            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == messageId }?.offset,
        )
        sourceNavigation.open(resolve = {
            withContext(Dispatchers.IO) {
                val resolver = NativeBookSourceResolver(currentStore)
                val authorization = anchor.navigationAuthorization
                    ?: resolver.captureNavigationAuthorization(bookId, anchor.snapshot)
                resolver.resolve(bookId, source, anchor.snapshot, grant, authorization) to
                    anchor.copy(navigationAuthorization = authorization)
            }
        }, deliver = { (verified, authorizedAnchor) ->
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

    fun updateProposalState(messageId: String, proposalId: String, transform: (AgentActionProposal) -> AgentActionProposal) {
        val updated = messages.map { msg ->
            if (msg.id != messageId) msg
            else msg.copy(proposals = msg.proposals.map { p -> if (p.id == proposalId) transform(p) else p })
        }
        messages = updated
        persist(activeId, updated, snapshot, skillId, config)
    }

    fun sendPrompt(rawInput: String, workloadOverride: String? = null) {
        if (rawInput.isBlank() || streaming) return
        if (!snapshot.selectionWithinBoundary) {
            requestError = context.getString(R.string.ai_selection_boundary)
            return
        }
        requestError = null
        statusNotice = null
        if (!config.isConfigured) {
            settingsOpen = true
            return
        }
        sourceNavigation.invalidate()
        onQueryBackInvalidated()
        val frozen = snapshot.copy()
        val effectiveSnapshot = if (quoteDismissed) frozen.copy(selectedText = null) else frozen
        val resolved = SlashCommandRegistry.resolve(rawInput, effectiveSnapshot, aiStore.skills(), preferChinese)
        val workload = workloadOverride ?: resolved.workload
        val selectedSkill = resolved.skillId ?: skillId
        val selectedConfig = config
        val requestView = viewAuthorization.takeIf { allContentForNextSend && workload in setOf("reading.agent", "reading.chat", "reading.explain") }
        allContentForNextSend = false
        val sourceBoundary = if (requestView != null) 1.0 else effectiveSnapshot.readingProgress
        val sourcePercent = if (requestView != null) 100 else effectiveSnapshot.progressPercent
        val history = messages
        var id = activeId
        if (id == null && sessions != null) {
            val session = sessions.create(bookId, rawInput.trim().take(40), effectiveSnapshot)
            id = session.id
            activeId = id
            aiStore.setActiveSession(bookId, id)
            sessionList = sessions.list(bookId)
        }
        val requestSession = id
        val user = AiChatMessage(
            id = UUID.randomUUID().toString(),
            role = AiRole.USER,
            content = rawInput.trim(),
            quote = effectiveSnapshot.selectedText,
            timestampMs = System.currentTimeMillis(),
            visibleFromProgress = sourcePercent,
            chapterIndex = effectiveSnapshot.chapterIndex,
            readOffset = effectiveSnapshot.readOffset,
            sourceChapterTitle = effectiveSnapshot.chapterTitle,
            sourceProgress = sourceBoundary,
        )
        val assistant = AiChatMessage(
            id = UUID.randomUUID().toString(),
            role = AiRole.ASSISTANT,
            content = "",
            quote = effectiveSnapshot.selectedText,
            timestampMs = System.currentTimeMillis(),
            visibleFromProgress = sourcePercent,
            chapterIndex = effectiveSnapshot.chapterIndex,
            readOffset = effectiveSnapshot.readOffset,
            sourceChapterTitle = effectiveSnapshot.chapterTitle,
            sourceProgress = sourceBoundary,
        )
        messages = history + user + assistant
        persist(requestSession, messages, effectiveSnapshot, selectedSkill, selectedConfig)
        draft = ""
        bookTab = false
        streaming = true
        activeToolLabel = null

        activeJob = scope.launch {
            val buffer = StringBuilder()
            try {
                val request = AiRequest(
                    id = UUID.randomUUID().toString(),
                    workload = workload,
                    snapshot = effectiveSnapshot,
                    prompt = resolved.prompt,
                    history = history,
                    skillId = selectedSkill,
                    preferChinese = preferChinese,
                    userAuthorized = true,
                    bookId = bookId,
                    bookViewAuthorization = requestView,
                    readingSessionId = readingSessionId,
                )
                gateway.executeAgentTurn(
                    request = request,
                    onEvent = { event ->
                        when (event) {
                            is AiResponseEvent.Status -> executionStage = event.stage
                            is AiResponseEvent.ToolCallStarted -> {
                                activeToolLabel = event.label
                                messages = messages.map { msg ->
                                    if (msg.id == assistant.id) {
                                        val trace = AgentToolTrace(event.callId, event.toolName, event.label, completed = false)
                                        msg.copy(toolTraces = msg.toolTraces.filterNot { it.callId == event.callId } + trace)
                                    } else msg
                                }
                            }
                            is AiResponseEvent.ToolCallCompleted -> {
                                activeToolLabel = null
                                messages = messages.map { msg ->
                                    if (msg.id == assistant.id) {
                                        val updatedTraces = msg.toolTraces.map { t ->
                                            if (t.callId == event.callId) t.copy(summary = event.summary, isError = event.isError, completed = true) else t
                                        }
                                        msg.copy(toolTraces = updatedTraces)
                                    } else msg
                                }
                            }
                            is AiResponseEvent.ProposalReady -> {
                                messages = messages.map { msg ->
                                    if (msg.id == assistant.id) {
                                        msg.copy(proposals = msg.proposals.filterNot { it.id == event.proposal.id } + event.proposal)
                                    } else msg
                                }
                            }
                            is AiResponseEvent.Citation -> {
                                messages = messages.map { msg ->
                                    if (msg.id == assistant.id) {
                                        msg.copy(citations = (msg.citations + event.citation).distinctBy { it.id })
                                    } else msg
                                }
                            }
                            else -> Unit
                        }
                    },
                    onDelta = { delta ->
                        buffer.append(delta)
                        messages = messages.map { msg ->
                            if (msg.id == assistant.id) msg.copy(content = buffer.toString()) else msg
                        }
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                messages = messages.map { msg ->
                    if (msg.id == assistant.id) {
                        msg.copy(
                            content = buffer.toString() + "\n[${context.getString(R.string.localization_ai_request_failed)}]",
                            isError = true,
                        )
                    } else msg
                }
                draft = rawInput
            } finally {
                persist(requestSession, messages, effectiveSnapshot, selectedSkill, selectedConfig)
                sessionList = sessions?.list(bookId).orEmpty()
                streaming = false
                executionStage = null
                activeToolLabel = null
                activeJob = null
            }
        }
    }

    // Quick actions originate from an explicit selection command, never a reading event.
    LaunchedEffect(initialQuickAction, initialTranslation, visible) {
        if (visible && initialQuickAction != null && !autoActionConsumed) {
            autoActionConsumed = true
            draft = initialTranslation?.let {
                "Translate from ${it.sourceLanguage} to ${it.targetLanguage}. Preserve meaning, paragraph structure and terminology:\n\n${it.text}"
            } ?: when (initialQuickAction) {
                AiQuickAction.TRANSLATE_SELECTION -> "/translate"
                AiQuickAction.SUMMARIZE_CHAPTER -> "/summarize"
                AiQuickAction.KEY_TAKEAWAYS -> "/outline"
                AiQuickAction.EXPLAIN_SELECTION -> AiReadingPrompts.quickActionPrompt(initialQuickAction, snapshot, preferChinese)
            }
        }
    }
    DisposableEffect(bookId) {
        onDispose {
            activeJob?.cancel()
            sourceNavigation.invalidate()
        }
    }
    LaunchedEffect(visible, pendingQueryBackScroll, visibleMessages.size) {
        val anchor = pendingQueryBackScroll ?: return@LaunchedEffect
        if (!visible) return@LaunchedEffect
        anchor.scrollPosition(visibleMessages.map { it.id })?.let { (index, offset) ->
            listState.scrollToItem(index, offset)
        }
        pendingQueryBackScroll = null
    }
    var previousMessageIds by remember(bookId, activeId) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(messages.lastOrNull()?.id, activeId) {
        val appended = messages.lastOrNull()?.id?.let { it !in previousMessageIds } == true
        previousMessageIds = messages.map { it.id }.toSet()
        if (appended && pendingQueryBackScroll == null && restoreRequest == null && visibleMessages.isNotEmpty()) {
            listState.scrollToItem(visibleMessages.lastIndex)
        }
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
        if (!visible) {
            viewAuthorization = null
            allContentForNextSend = false
        }
    }
    if (!visible) return

    val panel: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(if (docked || expanded) 1f else 0.92f)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Minimal single-row top bar: Segmented [AI Assistant | Book Memory] + 3 compact icons
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = !bookTab,
                        onClick = { bookTab = false },
                        modifier = Modifier.testTag("tab_ai_assistant"),
                        label = { Text(stringResource(R.string.agent_ui_tab_assistant), maxLines = 1, softWrap = false) },
                    )
                    if (book != null && store != null) {
                        FilterChip(
                            selected = bookTab,
                            onClick = { bookTab = true },
                            modifier = Modifier.testTag("tab_book_memory"),
                            label = { Text(stringResource(R.string.agent_ui_tab_memory), maxLines = 1, softWrap = false) },
                        )
                    }
                }
                if (!bookTab) {
                    IconButton(enabled = !streaming, onClick = { sessionsOpen = true }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.Forum, stringResource(R.string.ai_sessions), modifier = Modifier.size(20.dp))
                    }
                }
                IconButton(onClick = { settingsOpen = true }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Default.Settings, stringResource(R.string.ai_settings), modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Default.Close, stringResource(R.string.close), modifier = Modifier.size(20.dp))
                }
            }

            requestError?.let { err ->
                Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            statusNotice?.let { notice ->
                Text(notice, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
            }

            if (bookTab && book != null && store != null) {
                UnifiedBookMemoryView(
                    book = book,
                    store = store,
                    snapshot = snapshot,
                    viewAuthorization = viewAuthorization,
                    onViewAuthorizationChange = { viewAuthorization = it },
                    onOpenSource = { openSource(it) },
                    onAskAiWithPrompt = { promptText ->
                        bookTab = false
                        sendPrompt(promptText)
                    },
                    initialSection = initialMemorySection,
                    taskScope = scope,
                    taskJobState = taskJobState,
                    listState = memoryListState,
                )
            } else {
                if (fullView) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Checkbox(
                            checked = allContentForNextSend,
                            onCheckedChange = { allContentForNextSend = it },
                            enabled = !streaming,
                        )
                        Text(
                            stringResource(R.string.inkflow_ai_send_all_once),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (!config.isConfigured) {
                    Text(stringResource(R.string.ai_settings_summary), style = MaterialTheme.typography.bodySmall)
                }

                // Clean Claude/Codex style conversation stream
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (visibleMessages.isEmpty()) {
                        item {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.agent_ui_empty_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = stringResource(R.string.agent_ui_empty_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (snapshot.chapterTitle.isNotBlank()) {
                                    Text(
                                        text = "${snapshot.bookTitle} · ${snapshot.chapterTitle} (${snapshot.progressPercent}%)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    items(visibleMessages, key = { it.id }) { message ->
                        val isUser = message.role == AiRole.USER
                        if (isUser) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                Surface(
                                    modifier = Modifier.widthIn(max = 320.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    color = if (isEInk) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                                    border = if (isEInk) BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null,
                                ) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        message.quote?.takeIf { it.isNotBlank() }?.let { quote ->
                                            Text(
                                                text = "“${quote.take(180)}”",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(message.content, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        } else {
                            val isLatestStreaming = streaming && message.id == visibleMessages.lastOrNull()?.id
                            val visibleCitations = message.citations.filter { citation ->
                                citation.bookId == bookId && (fullView || citation.source.progress <= displaySnapshot.readingProgress)
                            }
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AgentToolTraceCard(
                                    traces = message.toolTraces,
                                    activeToolLabel = if (isLatestStreaming) activeToolLabel else null,
                                )
                                if (message.content.isNotBlank()) {
                                    SelectionContainer {
                                        AiMarkdownText(message.content, visibleCitations)
                                    }
                                }
                                if (visibleCitations.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        visibleCitations.forEachIndexed { index, citation ->
                                            AssistChip(
                                                onClick = { openSource(citation.source, message.id) },
                                                label = {
                                                    Text(
                                                        "[${index + 1}] ${citation.source.chapterTitle.ifBlank { citation.source.text.take(18) }}",
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                                message.proposals.forEach { proposal ->
                                    AgentProposalCard(
                                        proposal = proposal,
                                        onApplyMemory = { memProposal, edited ->
                                            scope.launch {
                                                try {
                                                    val actionId = withContext(Dispatchers.IO) {
                                                        memoryStore.applyProposal(bookId, memProposal, snapshot, edited)
                                                    }
                                                    updateProposalState(message.id, memProposal.id) { current ->
                                                        if (current is AgentActionProposal.MemoryUpdate) {
                                                            current.copy(
                                                                markdown = edited ?: current.markdown,
                                                                status = AgentProposalStatus.APPLIED,
                                                                appliedActionId = actionId,
                                                            )
                                                        } else current
                                                    }
                                                    statusNotice = context.getString(R.string.agent_ui_memory_saved)
                                                } catch (_: Exception) {
                                                    requestError = context.getString(R.string.p1_error)
                                                }
                                            }
                                        },
                                        onUndoMemory = { actionId ->
                                            val currentStore = store ?: return@AgentProposalCard
                                            scope.launch {
                                                val result = withContext(Dispatchers.IO) {
                                                    NativeReadingActions(currentStore).undo(actionId)
                                                }
                                                if (result == NativeReadingUndoResult.UNDONE) {
                                                    updateProposalState(message.id, proposal.id) { current ->
                                                        if (current is AgentActionProposal.MemoryUpdate) {
                                                            current.copy(status = AgentProposalStatus.PENDING, appliedActionId = null)
                                                        } else current
                                                    }
                                                    statusNotice = context.getString(R.string.agent_ui_memory_undone)
                                                } else {
                                                    statusNotice = context.localizedUndoResult(result)
                                                }
                                            }
                                        },
                                        onApplyNote = { noteProposal ->
                                            onSaveToNotes(
                                                noteProposal.title,
                                                noteProposal.content,
                                                noteProposal.quote,
                                                snapshot.copy(
                                                    chapterTitle = noteProposal.chapterTitle.ifBlank { snapshot.chapterTitle },
                                                    selectedText = noteProposal.quote,
                                                    precedingContext = "",
                                                ),
                                            )
                                            updateProposalState(message.id, noteProposal.id) { current ->
                                                if (current is AgentActionProposal.NoteSave) {
                                                    current.copy(status = AgentProposalStatus.APPLIED)
                                                } else current
                                            }
                                        },
                                        onDismissProposal = { proposalId ->
                                            updateProposalState(message.id, proposalId) { current ->
                                                when (current) {
                                                    is AgentActionProposal.MemoryUpdate -> current.copy(status = AgentProposalStatus.DISMISSED)
                                                    is AgentActionProposal.NoteSave -> current.copy(status = AgentProposalStatus.DISMISSED)
                                                    is AgentActionProposal.ChapterQuiz -> current.copy(status = AgentProposalStatus.DISMISSED)
                                                    is AgentActionProposal.BatchOrganize -> current.copy(status = AgentProposalStatus.DISMISSED)
                                                }
                                            }
                                        },
                                        onOpenQuizSource = { src -> openSource(src, message.id) },
                                        onStartBatchOrganize = { orgProposal, chosenScope ->
                                            val currentBook = book ?: return@AgentProposalCard
                                            val currentStore = store ?: return@AgentProposalCard
                                            scope.launch {
                                                try {
                                                    val kind = when (orgProposal.targetKind) {
                                                        "atlas" -> NativeBookGenerationKind.ATLAS
                                                        "notes" -> NativeBookGenerationKind.NOTES
                                                        else -> NativeBookGenerationKind.WIKI
                                                    }
                                                    val service = NativeBookGenerationService(context, currentStore)
                                                    val plan = withContext(Dispatchers.IO) { service.plan(currentBook, snapshot, kind, chosenScope) }
                                                    if (plan.chapterHrefs.isEmpty()) {
                                                        statusNotice = context.getString(R.string.p1_generate_empty)
                                                    } else {
                                                        val task = withContext(Dispatchers.IO) {
                                                            service.create(plan, userAuthorized = true, scopeAuthorized = chosenScope != GenerationScope.READ_BOUNDARY)
                                                        }
                                                        updateProposalState(message.id, orgProposal.id) { current ->
                                                            if (current is AgentActionProposal.BatchOrganize) current.copy(status = AgentProposalStatus.APPLIED) else current
                                                        }
                                                        taskJobState.value = scope.launch {
                                                            runCatching { service.run(currentBook.id, task.id, true) {} }
                                                        }
                                                        bookTab = true
                                                    }
                                                } catch (_: Exception) {
                                                    requestError = context.getString(R.string.p1_error)
                                                }
                                            }
                                        },
                                    )
                                }
                                if (message.content.isNotBlank() && !message.isError && !streaming && message.sourceProgress <= snapshot.readingProgress) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(
                                            onClick = {
                                                onSaveToNotes(
                                                    message.sourceChapterTitle.ifBlank { snapshot.bookTitle },
                                                    message.content,
                                                    message.quote,
                                                    snapshot.copy(
                                                        chapterTitle = message.sourceChapterTitle,
                                                        selectedText = message.quote,
                                                        precedingContext = "",
                                                        progressPercent = message.visibleFromProgress,
                                                        readingProgress = message.sourceProgress,
                                                        chapterIndex = message.chapterIndex,
                                                        readOffset = message.readOffset,
                                                    ),
                                                )
                                            },
                                        ) { Text(stringResource(R.string.ai_save_to_notes)) }
                                    }
                                }
                            }
                        }
                    }
                }

                if (streaming && activeToolLabel == null && !isEInk) {
                    executionStage?.let { stage ->
                        Text(
                            text = stringResource(
                                when (stage) {
                                    AiExecutionStage.READING_MATERIALS -> R.string.inkflow_ai_reading_materials
                                    AiExecutionStage.CONTEXT_READY -> R.string.inkflow_ai_context_ready
                                    AiExecutionStage.GENERATING -> R.string.inkflow_ai_generating
                                    AiExecutionStage.VALIDATING_SOURCES -> R.string.inkflow_ai_verifying_sources
                                },
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }

                AgentComposerBar(
                    draft = draft,
                    onDraftChange = { draft = it },
                    selectedQuote = snapshot.selectedText.takeUnless { quoteDismissed },
                    onClearQuote = { quoteDismissed = true },
                    streaming = streaming,
                    skills = aiStore.skills(),
                    preferChinese = preferChinese,
                    onSend = { text -> sendPrompt(text) },
                    onStop = { activeJob?.cancel() },
                )
            }
        }
    }

    if (docked) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
            Surface(Modifier.width(panelWidth.dp).fillMaxHeight(), tonalElevation = if (isEInk) 0.dp else 4.dp) {
                Box {
                    panel()
                    Box(
                        Modifier
                            .align(Alignment.CenterStart)
                            .width(12.dp)
                            .fillMaxHeight()
                            .pointerInput(density) {
                                detectHorizontalDragGestures { change, amount ->
                                    change.consume()
                                    resizePanel((latestWidth - amount / density.density).coerceIn(380f, 440f))
                                }
                            },
                    )
                }
            }
        }
    } else {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            content = { panel() },
        )
    }

    if (settingsOpen) {
        AiSettingsScreen(
            onDismiss = {
                config = aiStore.loadConfig()
                settingsOpen = false
            },
            bookStore = store,
        )
    }
    if (sessionsOpen) {
        AlertDialog(
            onDismissRequest = { sessionsOpen = false },
            title = { Text(stringResource(R.string.ai_sessions)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    item {
                        TextButton(
                            onClick = {
                                activeId = null
                                messages = emptyList()
                                skillId = "reading.general"
                                sessionsOpen = false
                            },
                        ) { Text(stringResource(R.string.ai_new_session)) }
                    }
                    items(sessionList, key = { it.id }) { session ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    activeId = session.id
                                    aiStore.setActiveSession(bookId, session.id)
                                    messages = sessions?.loadMessages(bookId, session.id).orEmpty()
                                    skillId = session.skillId
                                    sessionsOpen = false
                                },
                            ) { Text(session.title.ifBlank { session.id.take(8) }, maxLines = 2) }
                            IconButton(
                                onClick = {
                                    renameSessionId = session.id
                                    renameTitle = session.title
                                    renameOpen = true
                                },
                            ) { Icon(Icons.Default.Edit, stringResource(R.string.ai_rename_session)) }
                            IconButton(
                                onClick = {
                                    sessions?.delete(bookId, session.id)
                                    sessionList = sessions?.list(bookId).orEmpty()
                                    if (activeId == session.id) {
                                        activeId = null
                                        messages = emptyList()
                                        skillId = "reading.general"
                                    }
                                },
                            ) { Icon(Icons.Default.Delete, stringResource(R.string.ai_delete_item)) }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { sessionsOpen = false }) { Text(stringResource(R.string.close)) }
            },
        )
    }
    if (renameOpen) {
        AlertDialog(
            onDismissRequest = { renameOpen = false },
            title = { Text(stringResource(R.string.ai_rename_session)) },
            text = { OutlinedTextField(renameTitle, { renameTitle = it }, singleLine = true) },
            confirmButton = {
                TextButton(
                    enabled = renameTitle.isNotBlank(),
                    onClick = {
                        renameSessionId?.let { sessions?.rename(bookId, it, renameTitle) }
                        sessionList = sessions?.list(bookId).orEmpty()
                        renameOpen = false
                    },
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { renameOpen = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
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
