package com.aceinandroid.inkflow.ui.ai

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aceinandroid.inkflow.R

/** Place above the reader body; no timers or animation, including on E-INK. */
@Composable
fun QueryBackBar(
    onReturnToReading: () -> Unit,
    onReturnToAi: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onReturnToReading, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Text(stringResource(R.string.inkflow_query_back_reading))
            }
            TextButton(onClick = onReturnToAi, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Text(stringResource(R.string.inkflow_query_back_ai))
            }
            IconButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 56.dp)) {
                Icon(Icons.Default.Close, stringResource(R.string.inkflow_query_back_dismiss))
            }
        }
    }
}
