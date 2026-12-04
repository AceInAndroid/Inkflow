package com.aceinandroid.inkflow.ui.ai

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Quiz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aceinandroid.inkflow.R
import com.aceinandroid.inkflow.core.ai.*
import com.aceinandroid.inkflow.ui.theme.LocalEInkConfig

/**
 * Claude Code / Codex style collapsible tool execution trace card.
 * Displays real local tool invocations only; never invents hidden reasoning steps.
 */
@Composable
internal fun AgentToolTraceCard(
    traces: List<AgentToolTrace>,
    activeToolLabel: String? = null,
) {
    if (traces.isEmpty() && activeToolLabel.isNullOrBlank()) return
    val isEInk = LocalEInkConfig.current.enabled
    var expanded by remember(traces.size, activeToolLabel) { mutableStateOf(false) }
    val border = if (isEInk) BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = if (isEInk) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = border,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Build,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val headline = if (!activeToolLabel.isNullOrBlank()) {
                    stringResource(R.string.agent_ui_trace_running, activeToolLabel)
                } else {
                    val preview = traces.takeLast(2).joinToString(" · ") { it.summary.ifBlank { it.label } }
                    val countText = stringResource(R.string.agent_ui_trace_completed, traces.size)
                    if (preview.isNotBlank()) "$countText · $preview" else countText
                }
                Text(
                    text = headline,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    traces.forEach { trace ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = if (trace.isError) Icons.Default.ErrorOutline else Icons.Default.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = if (trace.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = trace.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                            )
                            if (trace.summary.isNotBlank()) {
                                Text(
                                    text = "· ${trace.summary}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AgentProposalCard(
    proposal: AgentActionProposal,
    onApplyMemory: (AgentActionProposal.MemoryUpdate, String?) -> Unit,
    onUndoMemory: (String) -> Unit,
    onApplyNote: (AgentActionProposal.NoteSave) -> Unit,
    onDismissProposal: (String) -> Unit,
    onOpenQuizSource: ((BookMaterialSource) -> Unit)?,
    onStartBatchOrganize: (AgentActionProposal.BatchOrganize, GenerationScope) -> Unit,
) {
    when (proposal) {
        is AgentActionProposal.MemoryUpdate -> MemoryProposalCard(
            proposal = proposal,
            onApply = { edited -> onApplyMemory(proposal, edited) },
            onUndo = onUndoMemory,
            onDismiss = { onDismissProposal(proposal.id) },
        )
        is AgentActionProposal.NoteSave -> NoteSaveProposalCard(
            proposal = proposal,
            onApply = { onApplyNote(proposal) },
            onDismiss = { onDismissProposal(proposal.id) },
        )
        is AgentActionProposal.ChapterQuiz -> ChapterQuizProposalCard(
            proposal = proposal,
            onOpenSource = onOpenQuizSource,
        )
        is AgentActionProposal.BatchOrganize -> BatchOrganizeProposalCard(
            proposal = proposal,
            onConfirm = { scope -> onStartBatchOrganize(proposal, scope) },
            onDismiss = { onDismissProposal(proposal.id) },
        )
    }
}

@Composable
private fun MemoryProposalCard(
    proposal: AgentActionProposal.MemoryUpdate,
    onApply: (String?) -> Unit,
    onUndo: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (proposal.status == AgentProposalStatus.DISMISSED) return
    val isEInk = LocalEInkConfig.current.enabled
    var editing by remember(proposal.id) { mutableStateOf(false) }
    var draft by remember(proposal.id) { mutableStateOf(proposal.markdown) }
    val targetLabel = if (proposal.scope == MemoryTargetScope.GLOBAL) {
        stringResource(R.string.agent_ui_memory_global)
    } else {
        memorySectionLabel(proposal.section ?: BookMemorySection.REFLECTIONS)
    }

    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (isEInk) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Psychology, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = stringResource(R.string.agent_ui_proposal_memory_title, targetLabel),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
            }
            if (proposal.title.isNotBlank()) {
                Text(proposal.title, style = MaterialTheme.typography.titleSmall)
            }
            if (proposal.summary.isNotBlank()) {
                Text(proposal.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (editing) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 8,
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(Modifier.padding(10.dp)) { AiMarkdownText(draft) }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (proposal.status == AgentProposalStatus.APPLIED) {
                    Text(
                        text = stringResource(R.string.agent_ui_applied_memory),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    proposal.appliedActionId?.let { actionId ->
                        TextButton(onClick = { onUndo(actionId) }) { Text(stringResource(R.string.agent_ui_undo)) }
                    }
                } else {
                    Button(
                        enabled = draft.isNotBlank(),
                        onClick = {
                            editing = false
                            onApply(draft.takeIf { it != proposal.markdown })
                        },
                    ) { Text(stringResource(R.string.agent_ui_apply_memory)) }
                    OutlinedButton(onClick = { editing = !editing }) {
                        Icon(Icons.Default.Edit, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.agent_ui_edit_before_save))
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, stringResource(R.string.agent_ui_dismiss))
                    }
                }
            }
        }
    }
}

@Composable
private fun NoteSaveProposalCard(
    proposal: AgentActionProposal.NoteSave,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (proposal.status == AgentProposalStatus.DISMISSED) return
    OutlinedCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.BookmarkAdd, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.agent_ui_proposal_note_title), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            }
            Text(proposal.title, style = MaterialTheme.typography.titleSmall)
            Text(proposal.content.take(500), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (proposal.status == AgentProposalStatus.APPLIED) {
                    Text(stringResource(R.string.ai_saved_to_notes), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                } else {
                    Button(onClick = onApply) { Text(stringResource(R.string.ai_save_to_notes)) }
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.agent_ui_dismiss)) }
                }
            }
        }
    }
}

@Composable
private fun ChapterQuizProposalCard(
    proposal: AgentActionProposal.ChapterQuiz,
    onOpenSource: ((BookMaterialSource) -> Unit)?,
) {
    var selectedAnswers by remember(proposal.id) { mutableStateOf(mapOf<String, Int>()) }
    OutlinedCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Quiz, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = stringResource(R.string.agent_ui_proposal_quiz_title, proposal.questions.size),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            proposal.questions.forEachIndexed { idx, item ->
                val picked = selectedAnswers[item.id]
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${idx + 1}. ${item.prompt}", style = MaterialTheme.typography.titleSmall)
                    item.options.forEachIndexed { optIdx, option ->
                        val chosen = picked == optIdx
                        val isCorrect = optIdx == item.correctIndex
                        OutlinedButton(
                            onClick = { if (picked == null) selectedAnswers = selectedAnswers + (item.id to optIdx) },
                            modifier = Modifier.fillMaxWidth(),
                            colors = when {
                                picked != null && isCorrect -> ButtonDefaults.outlinedButtonColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                                )
                                chosen && !isCorrect -> ButtonDefaults.outlinedButtonColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
                                )
                                else -> ButtonDefaults.outlinedButtonColors()
                            },
                        ) {
                            Text(option, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    if (picked == null) {
                        TextButton(onClick = { selectedAnswers = selectedAnswers + (item.id to -1) }) {
                            Text(stringResource(R.string.agent_ui_quiz_unsure))
                        }
                    } else {
                        val correct = picked == item.correctIndex
                        Text(
                            text = stringResource(if (correct) R.string.agent_ui_quiz_correct else R.string.agent_ui_quiz_review),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (correct) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                        )
                        if (item.explanation.isNotBlank()) {
                            Text(item.explanation, style = MaterialTheme.typography.bodySmall)
                        }
                        if (item.evidenceQuote.isNotBlank() && onOpenSource != null && item.chapterIndex >= 0) {
                            TextButton(onClick = {
                                onOpenSource(
                                    BookMaterialSource(
                                        chapterHref = item.chapterHref,
                                        chapterTitle = item.chapterTitle,
                                        cfi = "",
                                        text = item.evidenceQuote,
                                        progress = item.sourceProgress,
                                        chapterIndex = item.chapterIndex,
                                        endOffset = item.endOffset,
                                    ),
                                )
                            }) {
                                Text(stringResource(R.string.p1_open_source))
                            }
                        }
                    }
                }
                if (idx < proposal.questions.lastIndex) HorizontalDivider()
            }
        }
    }
}

@Composable
private fun BatchOrganizeProposalCard(
    proposal: AgentActionProposal.BatchOrganize,
    onConfirm: (GenerationScope) -> Unit,
    onDismiss: () -> Unit,
) {
    if (proposal.status == AgentProposalStatus.DISMISSED) return
    var selectedScope by remember(proposal.id) { mutableStateOf(proposal.suggestedScope) }
    OutlinedCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.AutoMirrored.Filled.LibraryBooks, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.agent_ui_proposal_organize_title), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            }
            if (proposal.reason.isNotBlank()) {
                Text(proposal.reason, style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GenerationScope.entries.forEach { scopeOption ->
                    FilterChip(
                        selected = selectedScope == scopeOption,
                        onClick = { selectedScope = scopeOption },
                        label = {
                            Text(
                                stringResource(
                                    when (scopeOption) {
                                        GenerationScope.READ_BOUNDARY -> R.string.inkflow_scope_read
                                        GenerationScope.SELECTED_CHAPTERS -> R.string.inkflow_scope_selected
                                        GenerationScope.WHOLE_BOOK -> R.string.inkflow_scope_whole
                                    },
                                ),
                            )
                        },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onConfirm(selectedScope) }) { Text(stringResource(R.string.p1_generate_start)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.agent_ui_dismiss)) }
            }
        }
    }
}

@Composable
internal fun memorySectionLabel(section: BookMemorySection): String = stringResource(
    when (section) {
        BookMemorySection.OVERVIEW -> R.string.agent_ui_memory_section_overview
        BookMemorySection.CHARACTERS -> R.string.agent_ui_memory_section_characters
        BookMemorySection.CONCEPTS -> R.string.agent_ui_memory_section_concepts
        BookMemorySection.QUESTIONS -> R.string.agent_ui_memory_section_questions
        BookMemorySection.REFLECTIONS -> R.string.agent_ui_memory_section_reflections
    },
)
