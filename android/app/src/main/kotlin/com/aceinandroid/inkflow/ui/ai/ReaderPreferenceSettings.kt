package com.aceinandroid.inkflow.ui.ai

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.NativeProgressIdentity
import com.aceinandroid.inkflow.R
import com.aceinandroid.inkflow.ai.NativeAiStore
import com.aceinandroid.inkflow.ai.NativeReaderPreferenceExpectation
import com.aceinandroid.inkflow.ai.NativeReaderPreferencePresentation
import com.aceinandroid.inkflow.ai.NativeReadingActions
import com.aceinandroid.inkflow.ai.NativeReadingUndoResult
import com.aceinandroid.inkflow.ai.ReadingActionRecord
import com.aceinandroid.inkflow.core.ai.ReaderProfileStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private data class PreferenceView(
    val presentation: NativeReaderPreferencePresentation,
    val history: List<ReadingActionRecord>,
)
private data class PreferenceApproval(
    val expected: NativeReaderPreferenceExpectation,
    val kind: String,
    val choice: String? = null,
    val action: ReadingActionRecord? = null,
)

/** Local projection and explicit actions only. Opening this section never enters an AI gateway. */
@Composable
internal fun ReaderPreferenceSettings(books: BookStore) {
    var preferenceKey by remember { mutableStateOf("explanationDepth") }
    val context = LocalContext.current
    val ai = remember(context) { NativeAiStore(context) }
    val actions = remember(books) { NativeReadingActions(books).readerPreferences }
    val scope = rememberCoroutineScope()
    var enabled by remember(books) { mutableStateOf<Boolean?>(null) }
    var view by remember(books, preferenceKey) { mutableStateOf<PreferenceView?>(null) }
    var busy by remember(books, preferenceKey) { mutableStateOf(true) }
    var message by remember(books) { mutableStateOf<Int?>(null) }
    var approval by remember(books, preferenceKey) { mutableStateOf<PreferenceApproval?>(null) }
    var historyOpen by remember(books) { mutableStateOf(false) }

    suspend fun refresh() {
        enabled = withContext(Dispatchers.IO) { ai.readingPreferencesEnabled() }
        view = withContext(Dispatchers.IO) {
            PreferenceView(actions.presentation(preferenceKey),
                actions.history().filter { it.targetId == preferenceKey })
        }
    }
    fun perform(operation: () -> Int?) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                message = withContext(Dispatchers.IO) { operation() }
                refresh()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                message = if (failure is IllegalArgumentException && failure.message == "Preference state changed")
                    R.string.reader_preferences_changed else R.string.reader_preferences_failed
                // Never leave a stale displayed expectation actionable after a failed refresh.
                view = null
                try { refresh() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* The localized error and retry remain visible. */ }
            } finally { busy = false }
        }
    }
    LaunchedEffect(actions, ai, preferenceKey) {
        try { refresh() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message = R.string.reader_preferences_failed }
        finally { busy = false }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val displayed = view
            Row(Modifier.fillMaxWidth().testTag("reader_preferences_gate")
                .toggleable(value = enabled == true, enabled = !busy && enabled != null,
                    role = Role.Switch, onValueChange = { checked ->
                        perform { ai.setReadingPreferencesEnabled(checked); null }
                    }), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.reader_preferences_beta), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium)
                Switch(checked = enabled == true, onCheckedChange = null,
                    enabled = !busy && enabled != null)
            }
            Text(stringResource(R.string.reader_preferences_scope), style = MaterialTheme.typography.bodySmall)
            if (displayed == null) {
                if (busy) Text(stringResource(R.string.reader_preferences_loading))
                else TextButton(onClick = { perform { null } }) {
                    Text(stringResource(R.string.reader_preferences_retry))
                }
            } else {
                if (enabled != true) Text(stringResource(R.string.reader_preferences_off),
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !busy, onClick = { preferenceKey = "explanationDepth" }) {
                        Text(stringResource(R.string.reader_preferences_depth))
                    }
                    TextButton(enabled = !busy, onClick = { preferenceKey = "outputStructure" },
                        modifier = Modifier.testTag("reader_preferences_structure_tab")) {
                        Text(stringResource(R.string.reader_preferences_structure))
                    }
                }
                Text(stringResource(if (preferenceKey == "outputStructure") R.string.reader_preferences_structure
                    else R.string.reader_preferences_depth), style = MaterialTheme.typography.titleSmall)
                val choice = displayed.presentation.choice
                val label = choice?.let { stringResource(choiceLabel(it)) }
                Text(when (displayed.presentation.status) {
                    ReaderProfileStatus.CONFIRMED -> stringResource(R.string.reader_preferences_confirmed, label.orEmpty())
                    ReaderProfileStatus.REJECTED -> stringResource(R.string.reader_preferences_rejected, label.orEmpty())
                    ReaderProfileStatus.CANDIDATE -> stringResource(R.string.reader_preferences_unconfirmed)
                    null -> stringResource(R.string.reader_preferences_default)
                }, Modifier.testTag("reader_preferences_summary"))
                // Stack controls so every label wraps at large font sizes and on narrow screens.
                val options = if (preferenceKey == "explanationDepth") listOf("brief", "balanced", "detailed")
                    else listOfNotNull(choice.takeIf { displayed.presentation.status == ReaderProfileStatus.CANDIDATE })
                if (preferenceKey == "outputStructure" && choice == null)
                    Text(stringResource(R.string.reader_preferences_structure_waiting), style = MaterialTheme.typography.bodySmall)
                options.forEach { option ->
                    OutlinedButton(modifier = Modifier.fillMaxWidth().testTag("reader_preference_$option"),
                        enabled = enabled == true && !busy, onClick = {
                            approval = PreferenceApproval(displayed.presentation.expectation, "confirm", option)
                        }) { Text(stringResource(choiceLabel(option))) }
                }
                if (choice != null && displayed.presentation.status != ReaderProfileStatus.REJECTED) {
                    TextButton(enabled = !busy, onClick = {
                        approval = PreferenceApproval(displayed.presentation.expectation, "reject", choice)
                    }) { Text(stringResource(R.string.reader_preferences_reject)) }
                }
                TextButton(modifier = Modifier.testTag("reader_preferences_reset"), enabled = !busy, onClick = {
                    approval = PreferenceApproval(displayed.presentation.expectation, "reset")
                }) { Text(stringResource(R.string.reader_preferences_reset)) }
                TextButton(enabled = !busy, onClick = {
                    historyOpen = !historyOpen
                    perform { null }
                }) { Text(stringResource(if (historyOpen) R.string.reader_preferences_hide_history else R.string.reader_preferences_history)) }
                if (historyOpen) {
                    Text(stringResource(R.string.reader_preferences_history_scope), style = MaterialTheme.typography.bodySmall)
                    if (displayed.history.isEmpty()) Text(stringResource(R.string.reader_preferences_history_empty))
                    displayed.history.forEach { action ->
                        HorizontalDivider()
                        Text(stringResource(actionLabel(action.kind)), style = MaterialTheme.typography.titleSmall)
                        Text(preferenceTimestamp(context, action.createdAt), style = MaterialTheme.typography.bodySmall)
                        if (action.status == "undone") Text(stringResource(R.string.reader_preferences_undone))
                        else TextButton(modifier = Modifier.testTag("reader_preferences_undo:${action.id}"), enabled = !busy, onClick = {
                            approval = PreferenceApproval(displayed.presentation.expectation, "undo", action = action)
                        }) { Text(stringResource(R.string.undo)) }
                    }
                }
            }
            message?.let { Text(stringResource(it), Modifier.testTag("reader_preferences_message"),
                color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }

    approval?.let { pending ->
        val title = when (pending.kind) {
            "reset" -> R.string.reader_preferences_reset
            "reject" -> R.string.reader_preferences_reject
            "undo" -> R.string.undo
            else -> R.string.reader_preferences_confirm_title
        }
        val text = when (pending.kind) {
            "reset" -> stringResource(R.string.reader_preferences_reset_confirm)
            "reject" -> stringResource(R.string.reader_preferences_reject_confirm,
                stringResource(choiceLabel(requireNotNull(pending.choice))))
            "undo" -> stringResource(R.string.reader_preferences_undo_confirm,
                stringResource(actionLabel(requireNotNull(pending.action).kind)),
                preferenceTimestamp(context, requireNotNull(pending.action).createdAt))
            else -> stringResource(R.string.reader_preferences_confirm_body,
                stringResource(choiceLabel(requireNotNull(pending.choice))))
        }
        AlertDialog(onDismissRequest = { approval = null },
            title = { Text(stringResource(title)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(text) } },
            confirmButton = {
                TextButton(modifier = Modifier.testTag("reader_preferences_approve"), enabled = !busy, onClick = {
                    approval = null
                    perform {
                        val device = NativeProgressIdentity.getOrCreate(context)
                        when (pending.kind) {
                            "reset" -> { actions.reset(pending.expected, device, userAuthorized = true); R.string.reader_preferences_saved }
                            "reject" -> { actions.reject(pending.expected, requireNotNull(pending.choice), device,
                                userAuthorized = true); R.string.reader_preferences_saved }
                            "undo" -> when (actions.undo(requireNotNull(pending.action).id, pending.expected, device,
                                userAuthorized = true)) {
                                NativeReadingUndoResult.UNDONE -> R.string.reader_preferences_undone
                                NativeReadingUndoResult.CONFLICT -> R.string.reader_preferences_undo_conflict
                                NativeReadingUndoResult.EXPIRED -> R.string.reader_preferences_undo_expired
                                NativeReadingUndoResult.ALREADY_UNDONE -> R.string.reader_preferences_undo_already
                                NativeReadingUndoResult.MISSING, NativeReadingUndoResult.UNSUPPORTED -> R.string.reader_preferences_undo_unavailable
                            }
                            else -> { actions.confirm(pending.expected, requireNotNull(pending.choice), device,
                                userAuthorized = true); R.string.reader_preferences_saved }
                        }
                    }
                }) { Text(stringResource(R.string.reader_preferences_confirm)) }
            },
            dismissButton = { TextButton(onClick = { approval = null }) { Text(stringResource(R.string.cancel)) } })
    }
}

private fun choiceLabel(choice: String): Int = when (choice) {
    "brief" -> R.string.reader_preferences_brief
    "detailed" -> R.string.reader_preferences_detailed
    "bullets" -> R.string.reader_preferences_bullets
    "prose" -> R.string.reader_preferences_prose
    "outline" -> R.string.reader_preferences_outline
    else -> R.string.reader_preferences_balanced
}
private fun actionLabel(kind: String): Int = when (kind) {
    "profile.observe" -> R.string.reader_preferences_action_observe
    "profile.reset" -> R.string.reader_preferences_action_reset
    "profile.reject" -> R.string.reader_preferences_action_reject
    else -> R.string.reader_preferences_action_confirm
}

private fun preferenceTimestamp(context: Context, timestamp: Long): String {
    val date = Date(timestamp)
    return context.getString(R.string.reader_preferences_timestamp,
        DateFormat.getDateInstance(DateFormat.MEDIUM, context.resources.configuration.locales[0]).format(date),
        android.text.format.DateFormat.getTimeFormat(context).format(date))
}
