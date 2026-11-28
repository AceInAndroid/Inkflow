package com.aceinandroid.inkflow.ui.reader

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aceinandroid.inkflow.*
import com.aceinandroid.inkflow.R
import com.aceinandroid.inkflow.ui.theme.LocalEInkConfig
import java.io.File

/** A temporary view of the current chapter; it owns no navigation or persisted reader state. */
@Composable
internal fun NativeOriginalPreviewDialog(
    file: File, chapter: Chapter, fragments: List<EpubRenderFragment>, onDismiss: () -> Unit,
) {
    val activity = LocalActivity.current
    val eInk = LocalEInkConfig.current.enabled
    var selected by remember(file, chapter, fragments) { mutableStateOf<EpubRenderFragment?>(null) }
    var controller by remember(file, chapter, fragments) { mutableStateOf<NativeEpubOriginalPreviewController?>(null) }
    var failed by remember(file, chapter, fragments) { mutableStateOf(false) }
    LaunchedEffect(activity, file, chapter, fragments, selected) {
        failed = false
        val fragment = selected ?: return@LaunchedEffect
        val host = activity ?: run { failed = true; return@LaunchedEffect }
        var owned: NativeEpubOriginalPreviewController? = null
        try {
            when (val result = createNativeEpubOriginalPreview(host, file, chapter, fragment)) {
                is NativeEpubOriginalPreviewResult.Created -> {
                    owned = result.controller
                    controller = owned
                    kotlinx.coroutines.awaitCancellation()
                }
                is NativeEpubOriginalPreviewResult.Failed -> failed = true
            }
        } finally {
            if (controller === owned) controller = null
            owned?.close()
        }
    }
    Dialog(onDismissRequest = { if (selected != null) selected = null else onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    if (selected != null) TextButton(onClick = { selected = null }) { Text(stringResource(R.string.back)) }
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
                }
                Text(stringResource(R.string.inkflow_original_content), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.inkflow_original_limitations), style = MaterialTheme.typography.bodySmall)
                if (selected == null) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        fragments.forEachIndexed { index, fragment ->
                            TextButton(onClick = { selected = fragment }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                                Text(stringResource(if (fragment.kind == EpubRenderFragmentKind.TABLE)
                                    R.string.inkflow_original_table else R.string.inkflow_original_formula, index + 1))
                            }
                        }
                    }
                } else {
                    val current = controller
                    if (current != null) {
                        val state by current.state.collectAsState()
                        if (state.failure != null || state.phase == NativeEpubOriginalPreviewPhase.FAILED) {
                            Text(stringResource(R.string.inkflow_original_failed), color = MaterialTheme.colorScheme.error)
                        } else {
                            if (state.statistics.issues.isNotEmpty()) Text(stringResource(R.string.inkflow_original_blocked))
                            if (state.phase != NativeEpubOriginalPreviewPhase.VISUAL_READY) {
                                if (eInk) Text(stringResource(R.string.inkflow_original_loading))
                                else LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                            key(current) { AndroidView(factory = { current.view }, modifier = Modifier.fillMaxWidth().weight(1f)) }
                        }
                    } else if (failed) Text(stringResource(R.string.inkflow_original_failed), color = MaterialTheme.colorScheme.error)
                    else if (eInk) Text(stringResource(R.string.inkflow_original_loading)) else CircularProgressIndicator()
                }
            }
        }
    }
}
