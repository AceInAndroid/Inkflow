package com.aceinandroid.inkflow.ui.ai

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aceinandroid.inkflow.R
import com.aceinandroid.inkflow.core.ai.ReadingSkillRegistry
import com.aceinandroid.inkflow.core.ai.SlashCommand
import com.aceinandroid.inkflow.core.ai.SlashCommandRegistry
import com.aceinandroid.inkflow.ui.theme.LocalEInkConfig

/**
 * Clean Claude Code / Codex style composer bar:
 * - Optional removable selection quote chip
 * - Inline `/` slash-command & reading-skill completion overlay
 * - 4 contextual quick chips (adapts to whether text is selected)
 * - Pill composer field with send / stop action
 */
@Composable
internal fun AgentComposerBar(
    draft: String,
    onDraftChange: (String) -> Unit,
    selectedQuote: String?,
    onClearQuote: () -> Unit,
    streaming: Boolean,
    skills: ReadingSkillRegistry,
    preferChinese: Boolean,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
) {
    val isEInk = LocalEInkConfig.current.enabled
    val slashSuggestions = if (!streaming) SlashCommandRegistry.suggest(draft, skills) else emptyList()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (slashSuggestions.isNotEmpty()) {
            SlashCommandPopup(
                suggestions = slashSuggestions,
                preferChinese = preferChinese,
                onSelect = { cmd ->
                    if (cmd.command.startsWith("/skill ")) {
                        onDraftChange("${cmd.command} ")
                    } else {
                        onDraftChange("")
                        onSend(cmd.command)
                    }
                },
            )
        }

        selectedQuote?.takeIf { it.isNotBlank() }?.let { quote ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                border = if (isEInk) BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Default.FormatQuote, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(
                        text = quote.trim().take(240),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onClearQuote, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, stringResource(R.string.close), Modifier.size(16.dp))
                    }
                }
            }
        }

        if (slashSuggestions.isEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val hasSelection = !selectedQuote.isNullOrBlank()
                if (hasSelection) {
                    AssistChip(
                        enabled = !streaming,
                        onClick = { onSend(if (preferChinese) "请结合上下文简明解释这段选区。" else "Explain this selected passage concisely in context.") },
                        label = { Text(stringResource(R.string.agent_ui_chip_explain)) },
                    )
                    AssistChip(
                        enabled = !streaming,
                        onClick = { onSend("/translate") },
                        label = { Text(stringResource(R.string.agent_ui_chip_translate)) },
                    )
                    AssistChip(
                        enabled = !streaming,
                        onClick = { onSend("/remember") },
                        label = { Text(stringResource(R.string.agent_ui_chip_remember)) },
                    )
                } else {
                    AssistChip(
                        enabled = !streaming,
                        onClick = { onSend("/summarize") },
                        label = { Text(stringResource(R.string.agent_ui_chip_summarize)) },
                    )
                    AssistChip(
                        enabled = !streaming,
                        onClick = { onSend("/characters") },
                        label = { Text(stringResource(R.string.agent_ui_chip_characters)) },
                    )
                    AssistChip(
                        enabled = !streaming,
                        onClick = { onSend("/outline") },
                        label = { Text(stringResource(R.string.agent_ui_chip_outline)) },
                    )
                    AssistChip(
                        enabled = !streaming,
                        onClick = { onSend("/quiz") },
                        label = { Text(stringResource(R.string.agent_ui_chip_quiz)) },
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                modifier = Modifier.weight(1f),
                minLines = 1,
                maxLines = 4,
                shape = RoundedCornerShape(24.dp),
                leadingIcon = {
                    TextButton(
                        enabled = !streaming,
                        onClick = { onDraftChange(if (draft.trimStart().startsWith("/") || draft.trimStart().startsWith("／")) "" else "/") },
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.size(36.dp),
                    ) {
                        Text("/", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                },
                placeholder = {
                    Text(
                        text = stringResource(R.string.agent_ui_composer_hint),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
            if (streaming) {
                FilledIconButton(
                    onClick = onStop,
                    shape = CircleShape,
                    modifier = Modifier.size(48.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                ) {
                    Icon(Icons.Default.Stop, stringResource(R.string.ai_stop))
                }
            } else {
                FilledIconButton(
                    enabled = draft.isNotBlank(),
                    onClick = { onSend(draft) },
                    shape = CircleShape,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.ai_send))
                }
            }
        }
    }
}

@Composable
private fun SlashCommandPopup(
    suggestions: List<SlashCommand>,
    preferChinese: Boolean,
    onSelect: (SlashCommand) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 4.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(vertical = 6.dp)) {
            Text(
                text = stringResource(R.string.agent_ui_slash_header),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
            suggestions.take(6).forEach { item ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(item) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = item.command,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = item.localizedTitle(preferChinese),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = item.localizedSummary(preferChinese),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
