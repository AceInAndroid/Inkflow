package com.aceinandroid.inkflow.ui.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aceinandroid.inkflow.R
import com.aceinandroid.inkflow.ReaderAppearance
import com.aceinandroid.inkflow.ReaderPalette
import kotlin.math.roundToInt

internal enum class ReaderMenuSection(val label: Int, val icon: ImageVector) {
    CONTENTS(R.string.inkflow_menu_contents, Icons.AutoMirrored.Filled.List),
    NOTES(R.string.inkflow_menu_notes, Icons.Default.EditNote),
    PROGRESS(R.string.inkflow_menu_progress, Icons.Default.AutoStories),
    DISPLAY(R.string.inkflow_menu_display, Icons.Default.Brightness6),
    TYPESETTING(R.string.inkflow_menu_typesetting, Icons.Default.TextFields),
}

@Composable
internal fun ReaderMenuBar(eInk: Boolean, onSection: (ReaderMenuSection) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        ReaderMenuSection.entries.forEach { section ->
            TextButton(onClick = { onSection(section) },
                modifier = Modifier.weight(1f).heightIn(min = if (eInk) 56.dp else 48.dp),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 8.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(section.icon, null, Modifier.size(22.dp))
                    Text(stringResource(section.label), style = MaterialTheme.typography.labelMedium,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ReaderMenuSheet(
    section: ReaderMenuSection,
    chapterIndex: Int,
    chapterCount: Int,
    chapterOffset: Int,
    chapterLength: Int,
    hasToc: Boolean,
    canSearch: Boolean,
    canAnnotate: Boolean,
    reflowable: Boolean,
    paged: Boolean,
    appearance: ReaderAppearance,
    pageTurnAnimation: ReaderPageTurnAnimation,
    eInk: Boolean,
    automaticReadingEnabled: Boolean,
    automaticReadingSpeed: Float,
    onAutomaticReading: () -> Unit,
    onAutomaticReadingSpeed: (Float) -> Unit,
    onDismiss: () -> Unit,
    onContents: () -> Unit,
    onSearch: () -> Unit,
    onAnnotations: () -> Unit,
    onBookmarks: () -> Unit,
    onMaterials: () -> Unit,
    onChapter: (Int) -> Unit,
    onOffset: (Int) -> Unit,
    onBrightness: () -> Unit,
    onAppearance: (ReaderAppearance) -> Unit,
    onTypesetting: () -> Unit,
    onPageTurnAnimation: (ReaderPageTurnAnimation) -> Unit,
    onOriginalContent: (() -> Unit)? = null,
    onOutline: (() -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val maxHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.9f
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(section.label), style = MaterialTheme.typography.titleLarge)
            when (section) {
                ReaderMenuSection.CONTENTS -> {
                    if (hasToc) MenuAction(R.string.contents, onContents, eInk)
                    if (canSearch) MenuAction(R.string.search_in_book, onSearch, eInk)
                    onOutline?.let { MenuAction(R.string.inkflow_ai_outline, it, eInk) }
                    onOriginalContent?.let { MenuAction(R.string.inkflow_original_content, it, eInk) }
                }
                ReaderMenuSection.NOTES -> {
                    if (canAnnotate) MenuAction(R.string.annotations, onAnnotations, eInk)
                    MenuAction(R.string.bookmarks, onBookmarks, eInk)
                    MenuAction(R.string.inkflow_menu_materials, onMaterials, eInk)
                }
                ReaderMenuSection.PROGRESS -> {
                    if (chapterCount > 0) {
                        Text(stringResource(R.string.inkflow_menu_chapter, chapterIndex + 1, chapterCount))
                        var chapter by remember(chapterIndex, chapterCount) { mutableFloatStateOf(chapterIndex.toFloat()) }
                        if (chapterCount > 1) Slider(value = chapter, onValueChange = { chapter = it },
                            onValueChangeFinished = { onChapter(chapter.roundToInt().coerceIn(0, chapterCount - 1)) },
                            valueRange = 0f..(chapterCount - 1).toFloat())
                        if (reflowable && chapterLength > 0) {
                            var offset by remember(chapterIndex, chapterOffset, chapterLength) {
                                mutableFloatStateOf(chapterOffset.coerceIn(0, chapterLength).toFloat())
                            }
                            Text(stringResource(R.string.inkflow_menu_chapter_position))
                            Slider(value = offset, onValueChange = { offset = it },
                                onValueChangeFinished = { onOffset(offset.roundToInt().coerceIn(0, chapterLength)) },
                                valueRange = 0f..chapterLength.toFloat())
                        }
                    }
                }
                ReaderMenuSection.DISPLAY -> {
                    MenuAction(R.string.inkflow_reader_brightness_title, onBrightness, eInk)
                    Text(stringResource(R.string.reader_theme))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReaderPalette.entries.filter { it != ReaderPalette.CUSTOM }.forEach { palette ->
                            FilterChip(selected = appearance.palette == palette,
                                onClick = { onAppearance(appearance.copy(palette = palette)) },
                                label = { Text(stringResource(readerPaletteTitle(palette))) })
                        }
                    }
                }
                ReaderMenuSection.TYPESETTING -> {
                    if (paged && reflowable) {
                        MenuAction(if (automaticReadingEnabled) R.string.inkflow_auto_stop else R.string.inkflow_auto_start,
                            onAutomaticReading, eInk)
                        Text(stringResource(R.string.inkflow_auto_speed, automaticReadingSpeed))
                        Slider(value = automaticReadingSpeed, onValueChange = onAutomaticReadingSpeed,
                            valueRange = 0.5f..3f, steps = 4)
                        Text(stringResource(R.string.inkflow_auto_pause_hint), style = MaterialTheme.typography.bodySmall)
                    }
                    if (reflowable) MenuAction(R.string.reader_appearance, onTypesetting, eInk)
                    else Text(stringResource(R.string.inkflow_menu_fixed_layout))
                    if (paged && reflowable) {
                        Text(stringResource(R.string.inkflow_menu_animation))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ReaderPageTurnAnimation.entries.forEach { mode ->
                                FilterChip(selected = pageTurnAnimation == mode,
                                    onClick = { onPageTurnAnimation(mode) },
                                    label = { Text(stringResource(when (mode) {
                                        ReaderPageTurnAnimation.NONE -> R.string.inkflow_turn_none
                                        ReaderPageTurnAnimation.SLIDE -> R.string.inkflow_turn_slide
                                        ReaderPageTurnAnimation.COVER -> R.string.inkflow_turn_cover
                                    })) })
                            }
                        }
                        if (eInk) Text(stringResource(R.string.inkflow_turn_eink), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.close)) }
        }
    }
}

internal fun readerPaletteTitle(palette: ReaderPalette): Int = when (palette) {
    ReaderPalette.LIGHT -> R.string.theme_light
    ReaderPalette.WARM -> R.string.theme_warm
    ReaderPalette.SEPIA -> R.string.inkflow_skin_sepia
    ReaderPalette.GREEN -> R.string.inkflow_skin_green
    ReaderPalette.DARK -> R.string.theme_dark
    ReaderPalette.CUSTOM -> R.string.theme_custom
}

@Composable
private fun MenuAction(label: Int, onClick: () -> Unit, eInk: Boolean = false) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = if (eInk) 56.dp else 48.dp)) {
        Text(stringResource(label))
    }
}
