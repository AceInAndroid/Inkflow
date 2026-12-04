package com.aceinandroid.inkflow.ui.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.aceinandroid.inkflow.core.ai.AiCitation

private val CIRCLED_NUMBERS = listOf("①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧", "⑨", "⑩")
private val SOURCE_MARKER_REGEX = Regex("\\[\\[source:([A-Za-z0-9_.:-]{1,180})]]")
private val INLINE_TOKEN_REGEX = Regex("(\\*\\*[^*]+\\*\\*|`[^`]+`|\\[\\[source:[A-Za-z0-9_.:-]{1,180}]])")

@Composable
internal fun AiMarkdownText(
    markdown: String,
    citations: List<AiCitation> = emptyList(),
) {
    val citationIndexById = citations.mapIndexed { idx, c -> c.id to idx }.toMap()
    val accent = MaterialTheme.colorScheme.primary
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        markdown.lines().forEach { rawLine ->
            val heading = rawLine.takeWhile { it == '#' }.length.takeIf { it in 1..6 && rawLine.getOrNull(it) == ' ' } ?: 0
            val content = if (heading > 0) rawLine.drop(heading + 1) else rawLine.replace(Regex("^[-*] "), "• ")
            Text(
                buildAnnotatedString {
                    var offset = 0
                    INLINE_TOKEN_REGEX.findAll(content).forEach { match ->
                        append(content.substring(offset, match.range.first))
                        val token = match.value
                        when {
                            token.startsWith("**") -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                                append(token.drop(2).dropLast(2))
                            }
                            token.startsWith("`") -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) {
                                append(token.drop(1).dropLast(1))
                            }
                            else -> {
                                val id = SOURCE_MARKER_REGEX.matchEntire(token)?.groupValues?.getOrNull(1)
                                val idx = id?.let { citationIndexById[it] }
                                if (idx != null) {
                                    val badge = CIRCLED_NUMBERS.getOrNull(idx) ?: "[${idx + 1}]"
                                    withStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold)) {
                                        append(" $badge")
                                    }
                                }
                            }
                        }
                        offset = match.range.last + 1
                    }
                    append(content.substring(offset))
                },
                style = when (heading) {
                    1 -> MaterialTheme.typography.titleLarge
                    2, 3 -> MaterialTheme.typography.titleMedium
                    else -> MaterialTheme.typography.bodyMedium
                },
            )
        }
    }
}
