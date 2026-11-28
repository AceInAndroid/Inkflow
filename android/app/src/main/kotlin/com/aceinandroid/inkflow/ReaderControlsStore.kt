package com.aceinandroid.inkflow

import android.content.Context
import androidx.core.content.edit
import com.aceinandroid.inkflow.core.BookshelfViewMode
import com.aceinandroid.inkflow.core.EInkDisplayConfig
import com.aceinandroid.inkflow.core.ReaderEngineMode

class ReaderControlsStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        "native_reader_appearance", Context.MODE_PRIVATE)

    fun pageTurnAnimation(): com.aceinandroid.inkflow.ui.reader.ReaderPageTurnAnimation =
        com.aceinandroid.inkflow.ui.reader.ReaderPageTurnAnimation.entries.firstOrNull {
            it.name == preferences.getString("page_turn_animation", null)
        } ?: com.aceinandroid.inkflow.ui.reader.ReaderPageTurnAnimation.SLIDE

    fun setPageTurnAnimation(mode: com.aceinandroid.inkflow.ui.reader.ReaderPageTurnAnimation) {
        preferences.edit { putString("page_turn_animation", mode.name) }
    }

    fun automaticReadingSpeed(): Float = preferences.getFloat("auto_read_speed", 1f)
        .takeIf { it.isFinite() && it in 0.5f..3f } ?: 1f

    fun setAutomaticReadingSpeed(speed: Float) {
        require(speed.isFinite() && speed in 0.5f..3f)
        preferences.edit { putFloat("auto_read_speed", speed) }
    }

    fun edgeSelectionEnabled(): Boolean = preferences.getBoolean("edge_selection_enabled", false)
    fun setEdgeSelectionEnabled(enabled: Boolean) { preferences.edit().putBoolean("edge_selection_enabled", enabled).apply() }

    fun twoPageLayout(): Boolean = preferences.getBoolean("two_page_layout", false)
    fun setTwoPageLayout(enabled: Boolean) { preferences.edit().putBoolean("two_page_layout", enabled).apply() }

    fun swipeToTurnPage(): Boolean = preferences.getBoolean("swipe_to_turn_page", false)

    fun setSwipeToTurnPage(enabled: Boolean) {
        preferences.edit().putBoolean("swipe_to_turn_page", enabled).apply()
    }

    fun volumeKeysTurnPages(): Boolean = preferences.getBoolean("volume_key_turn_page", true)

    fun setVolumeKeysTurnPages(enabled: Boolean) {
        check(preferences.edit().putBoolean("volume_key_turn_page", enabled).commit()) {
            "Cannot save reader controls"
        }
    }

    fun readerEngineMode(): ReaderEngineMode {
        val raw = preferences.getString("reader_engine_mode", null)
        return ReaderEngineMode.entries.firstOrNull { it.name == raw } ?: ReaderEngineMode.NATIVE_PAGED
    }

    fun setReaderEngineMode(mode: ReaderEngineMode) {
        preferences.edit().putString("reader_engine_mode", mode.name).apply()
    }

    fun bookshelfViewMode(): BookshelfViewMode {
        val raw = preferences.getString("bookshelf_view_mode", null)
        return BookshelfViewMode.entries.firstOrNull { it.name == raw } ?: BookshelfViewMode.GRID
    }

    fun setBookshelfViewMode(mode: BookshelfViewMode) {
        preferences.edit().putString("bookshelf_view_mode", mode.name).apply()
    }

    fun eInkConfig(): EInkDisplayConfig = EInkDisplayConfig(
        enabled = preferences.getBoolean("eink_mode_enabled", false),
        highContrast = preferences.getBoolean("eink_high_contrast", true),
        disableAnimations = preferences.getBoolean("eink_disable_animations", true),
        largeTouchTargets = preferences.getBoolean("eink_large_touch_targets", true),
    )

    fun setEInkEnabled(enabled: Boolean) {
        preferences.edit().putBoolean("eink_mode_enabled", enabled).apply()
    }
}
