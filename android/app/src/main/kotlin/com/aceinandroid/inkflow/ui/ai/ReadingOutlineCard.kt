package com.aceinandroid.inkflow.ui.ai

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aceinandroid.inkflow.R
import com.aceinandroid.inkflow.core.ai.BookMaterial
import com.aceinandroid.inkflow.ui.theme.LocalEInkConfig

/** Displays only a material already accepted by the current safe projection. */
@Composable
internal fun ReadingOutlineCard(material: BookMaterial, child: Boolean, onSources: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().padding(start = if (child) 16.dp else 0.dp)
        .testTag("book_outline:${material.id}")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(material.title, style = if (child) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium)
            Text(stringResource(if (material.userCorrected) R.string.p1_corrected
                else if (material.epistemicStatus == "agentInference") R.string.p1_inference else R.string.p1_fact),
                style = MaterialTheme.typography.labelSmall)
            if (material.summary.isNotBlank()) Text(material.summary)
            if (material.body.isNotBlank() && material.body != material.summary) Text(material.body)
            TextButton(onClick = onSources, modifier = Modifier.heightIn(min = if (LocalEInkConfig.current.enabled) 56.dp else 48.dp)
                .testTag("book_outline_sources:${material.id}")) {
                Text(stringResource(R.string.p1_sources))
            }
        }
    }
}
