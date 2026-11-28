package com.aceinandroid.inkflow.ui.ai

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aceinandroid.inkflow.R
import com.aceinandroid.inkflow.ai.NativeBookCompletionPreview
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.BookCompletionArchive
import com.aceinandroid.inkflow.core.ai.BookCompletionDraft
import com.aceinandroid.inkflow.core.ai.ReadingOutcomeKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Local-only controls. Callbacks own repository I/O and the existing action/history boundary. */
@Composable
fun BookCompletionSection(
    bookId: Long,
    snapshot: ReadingContextSnapshot,
    policyId: String,
    archive: BookCompletionArchive?,
    loading: Boolean,
    loadFailed: Boolean,
    actionRunning: Boolean,
    onPrepare: suspend (String) -> NativeBookCompletionPreview,
    onComplete: (NativeBookCompletionPreview) -> Unit,
    onReopen: (BookCompletionArchive) -> Unit,
    onProcessPending: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Disposing the scope cancels an in-flight prepare; no old book/position/policy dialog survives.
    key(bookId, snapshot, policyId, archive) {
        CompletionSectionBody(bookId, snapshot, policyId, archive, loading, loadFailed, actionRunning,
            onPrepare, onComplete, onReopen, onProcessPending, onRefresh, modifier)
    }
}

@Composable
private fun CompletionSectionBody(
    bookId: Long, snapshot: ReadingContextSnapshot, policyId: String, archive: BookCompletionArchive?,
    loading: Boolean, loadFailed: Boolean, actionRunning: Boolean,
    onPrepare: suspend (String) -> NativeBookCompletionPreview,
    onComplete: (NativeBookCompletionPreview) -> Unit, onReopen: (BookCompletionArchive) -> Unit,
    onProcessPending: () -> Unit, onRefresh: () -> Unit, modifier: Modifier,
) {
    val scope = rememberCoroutineScope()
    var editor by remember { mutableStateOf(false) }
    var summary by remember { mutableStateOf(archive?.draft?.userSummary.orEmpty()) }
    var preparing by remember { mutableStateOf(false) }
    var prepareJob by remember { mutableStateOf<Job?>(null) }
    var displayed by remember { mutableStateOf<NativeBookCompletionPreview?>(null) }
    var reopenConfirm by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val enabled = !loading && !loadFailed && !actionRunning && !preparing
    // Match the repository's persisted binding; transient selection/context stay in the full
    // composition key above so changing either still disposes an open or in-flight preview.
    val bindingSnapshot = snapshot.copy(selectedText = null, precedingContext = "")
    fun cancelEditor() { prepareJob?.cancel(); editor = false; failed = false }

    Column(modifier.fillMaxWidth().testTag("book_completion_section"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.inkflow_book_completion_title), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.inkflow_book_completion_local), style = MaterialTheme.typography.bodySmall)
        if (loading) Text(stringResource(R.string.inkflow_book_completion_loading))
        if (loadFailed || (failed && !editor)) {
            Text(stringResource(R.string.inkflow_book_completion_error), color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = onRefresh, enabled = !loading && !actionRunning, modifier = Modifier.fillMaxWidth()) {
                CompletionButtonText(R.string.inkflow_book_completion_refresh)
            }
        }
        if (archive != null) {
            Text(stringResource(if (archive.state == "completed") R.string.inkflow_book_completion_completed
                else R.string.inkflow_book_completion_reopened), style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                CompletionButtonText(if (expanded) R.string.inkflow_book_completion_hide else R.string.inkflow_book_completion_show)
            }
            if (expanded) {
                Text(stringResource(R.string.inkflow_book_completion_historical), style = MaterialTheme.typography.bodySmall)
                val locale = LocalConfiguration.current.locales[0]
                val date = remember(locale, archive.completedAt) {
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(archive.completedAt))
                }
                Text(stringResource(R.string.inkflow_book_completion_date, date))
                Text(stringResource(R.string.inkflow_book_completion_summary_label), style = MaterialTheme.typography.labelLarge)
                Text(archive.draft.userSummary.ifBlank { stringResource(R.string.inkflow_book_completion_no_summary) })
                CompletionCounts(archive.draft)
                Text(stringResource(R.string.inkflow_book_completion_history_title), style = MaterialTheme.typography.labelLarge)
                Column(Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (archive.draft.outcomes.isEmpty() && archive.draft.materials.isEmpty())
                        Text(stringResource(R.string.inkflow_book_completion_no_items))
                    archive.draft.outcomes.forEach { outcome ->
                        Text(stringResource(R.string.inkflow_book_completion_history_item, outcome.title,
                            stringResource(completionStatusLabel(outcome.status))))
                    }
                    archive.draft.materials.forEach { material -> Text(material.title) }
                }
                Text(stringResource(R.string.inkflow_book_completion_historical_plan), style = MaterialTheme.typography.labelLarge)
                Text(archive.nextPlan.outcome?.title ?: stringResource(R.string.inkflow_book_completion_no_plan))
            }
        }
        if (archive == null || archive.state == "reopened") {
            Button(enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                failed = false; editor = true
            }) { CompletionButtonText(R.string.inkflow_book_completion_start) }
        } else {
            OutlinedButton(enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                onClick = { reopenConfirm = true }) { CompletionButtonText(R.string.inkflow_book_completion_reopen) }
        }
    }

    if (editor) CompletionDialog(onDismiss = ::cancelEditor) {
        Text(stringResource(R.string.inkflow_book_completion_start), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.inkflow_book_completion_local))
        OutlinedTextField(summary, { summary = it }, Modifier.fillMaxWidth().testTag("book_completion_summary"),
            enabled = !preparing, isError = summary.length > 10_000,
            label = { Text(stringResource(R.string.inkflow_book_completion_summary_label)) },
            supportingText = { Text(stringResource(R.string.inkflow_book_completion_summary_hint)) }, minLines = 3)
        if (failed) Text(stringResource(R.string.inkflow_book_completion_error), color = MaterialTheme.colorScheme.error)
        if (preparing) Text(stringResource(R.string.inkflow_book_completion_loading))
        Button(enabled = enabled && summary.length <= 10_000, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
            preparing = true; failed = false
            prepareJob = scope.launch {
                try {
                    val next = onPrepare(summary)
                    require(next.preview.draft.binding.bookId == bookId && next.preview.draft.binding.snapshot == bindingSnapshot &&
                        next.preview.draft.policyId == policyId && next.current == archive)
                    displayed = next; editor = false
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { failed = true }
                finally { preparing = false }
            }
        }) { CompletionButtonText(R.string.inkflow_book_completion_preview) }
        TextButton(onClick = ::cancelEditor, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            CompletionButtonText(R.string.inkflow_book_completion_cancel)
        }
    }
    displayed?.let { candidate ->
        CompletionDialog(onDismiss = { displayed = null }) {
            Text(stringResource(R.string.inkflow_book_completion_preview_title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.inkflow_book_completion_confirm_explanation))
            Text(stringResource(R.string.inkflow_book_completion_summary_label), style = MaterialTheme.typography.labelLarge)
            Text(candidate.preview.draft.userSummary.ifBlank { stringResource(R.string.inkflow_book_completion_no_summary) })
            CompletionCounts(candidate.preview.draft)
            Text(stringResource(R.string.inkflow_book_completion_next_plan), style = MaterialTheme.typography.labelLarge)
            Text(candidate.preview.nextPlan.outcome?.title ?: stringResource(R.string.inkflow_book_completion_no_plan))
            Button(enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                displayed = null; onComplete(candidate)
            }) { CompletionButtonText(R.string.inkflow_book_completion_confirm) }
            OutlinedButton(enabled = !actionRunning, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                displayed = null; onProcessPending()
            }) { CompletionButtonText(R.string.inkflow_book_completion_process) }
            TextButton(onClick = { displayed = null }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                CompletionButtonText(R.string.inkflow_book_completion_cancel)
            }
        }
    }
    if (reopenConfirm && archive != null) CompletionDialog(onDismiss = { reopenConfirm = false }) {
        Text(stringResource(R.string.inkflow_book_completion_reopen), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.inkflow_book_completion_reopen_explanation))
        Button(enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
            reopenConfirm = false; onReopen(archive)
        }) { CompletionButtonText(R.string.inkflow_book_completion_reopen_confirm) }
        TextButton(onClick = { reopenConfirm = false }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            CompletionButtonText(R.string.inkflow_book_completion_cancel)
        }
    }
}

/** The whole dialog scrolls, including its stacked buttons, at small sizes and large font scales. */
@Composable
private fun CompletionDialog(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val maxHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } * .85f
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 560.dp).fillMaxWidth(.94f).heightIn(max = maxHeight),
            shape = MaterialTheme.shapes.large, tonalElevation = 6.dp) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

@Composable private fun CompletionButtonText(resource: Int) {
    Text(stringResource(resource), textAlign = TextAlign.Center)
}

@Composable private fun CompletionCounts(draft: BookCompletionDraft) {
    Text(stringResource(R.string.inkflow_book_completion_counts,
        draft.outcomes.count { it.kind == ReadingOutcomeKind.GOAL },
        draft.outcomes.count { it.kind == ReadingOutcomeKind.CHECKPOINT },
        draft.outcomes.count { it.kind == ReadingOutcomeKind.DIFFICULTY },
        draft.outcomes.count { it.kind == ReadingOutcomeKind.CARD }, draft.materials.size))
}

private fun completionStatusLabel(status: String): Int = when (status) {
    "active" -> R.string.inkflow_book_completion_status_active
    "pending" -> R.string.inkflow_book_completion_status_pending
    "unresolved" -> R.string.inkflow_book_completion_status_unresolved
    "completed" -> R.string.inkflow_book_completion_status_completed
    "resolved" -> R.string.inkflow_book_completion_status_resolved
    "mastered" -> R.string.inkflow_book_completion_status_mastered
    "abandoned" -> R.string.inkflow_book_completion_status_abandoned
    else -> R.string.inkflow_book_completion_status_unknown
}
